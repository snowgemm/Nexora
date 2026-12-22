package com.snowgemm.nexora.saf;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * In-memory DocumentsProvider used only by connected instrumentation tests.
 * It deliberately does not depend on app-private or shared-storage directories.
 *
 * <p>Deliberately written in Java: this provider (and the grant activity) run in the
 * test package's own process, whose classpath is only the test APK. AGP does not
 * package kotlin-stdlib into the test APK (it treats it as provided by the app APK),
 * so Kotlin metadata calls such as {@code Intrinsics.checkNotNullParameter} crash that
 * process with NoClassDefFoundError.
 */
public class FixtureDocumentsProvider extends DocumentsProvider {
    private static final class Node {
        final String id;
        final String parentId;
        final String name;
        final String mimeType;
        byte[] content;

        Node(String id, String parentId, String name, String mimeType, byte[] content) {
            this.id = id;
            this.parentId = parentId;
            this.name = name;
            this.mimeType = mimeType;
            this.content = content;
        }

        boolean isDirectory() {
            return DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType);
        }
    }

    private static final java.util.List<String> EVENT_LOG =
            java.util.Collections.synchronizedList(new ArrayList<>());

    private static void record(String event) {
        EVENT_LOG.add(event);
        android.util.Log.w("FixtureMove", event);
    }

    private final Object lock = new Object();
    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final Map<String, CountDownLatch> pendingWrites = new ConcurrentHashMap<>();
    private final Map<String, Throwable> writeFailures = new ConcurrentHashMap<>();

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        List<Node> roots;
        synchronized (lock) {
            roots = new ArrayList<>();
            for (Node node : nodes.values()) {
                if (node.parentId == null) {
                    roots.add(node);
                }
            }
        }
        String[] columns = projectionOrDefault(projection, ROOT_COLUMNS);
        MatrixCursor cursor = new MatrixCursor(columns);
        for (Node root : roots) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put(DocumentsContract.Root.COLUMN_ROOT_ID, root.id);
            values.put(
                    DocumentsContract.Root.COLUMN_FLAGS,
                    DocumentsContract.Root.FLAG_SUPPORTS_CREATE
                            | DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD);
            values.put(DocumentsContract.Root.COLUMN_TITLE, "Nexora SAF Test");
            values.put(DocumentsContract.Root.COLUMN_DOCUMENT_ID, root.id);
            values.put(DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*");
            values.put(DocumentsContract.Root.COLUMN_AVAILABLE_BYTES, AVAILABLE_BYTES);
            addProjectedRow(cursor, values);
        }
        return cursor;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        Node node = requireNode(documentId);
        String[] columns = projectionOrDefault(projection, DOCUMENT_COLUMNS);
        MatrixCursor cursor = new MatrixCursor(columns);
        addProjectedRow(cursor, documentValues(node));
        return cursor;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        Node parent = requireNode(parentDocumentId);
        if (!parent.isDirectory()) {
            throw new FileNotFoundException("Parent is not a directory");
        }
        List<Node> children = new ArrayList<>();
        synchronized (lock) {
            for (Node node : nodes.values()) {
                if (parentDocumentId.equals(node.parentId)) {
                    children.add(node);
                }
            }
        }
        Collections.sort(children, (a, b) -> a.name.compareTo(b.name));
        String[] columns = projectionOrDefault(projection, DOCUMENT_COLUMNS);
        MatrixCursor cursor = new MatrixCursor(columns);
        for (Node child : children) {
            addProjectedRow(cursor, documentValues(child));
        }
        return cursor;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, Bundle queryArgs)
            throws FileNotFoundException {
        return queryChildDocuments(parentDocumentId, projection, (String) null);
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (signal != null) {
            signal.throwIfCanceled();
        }
        Node node = requireNode(documentId);
        if (node.isDirectory()) {
            throw new FileNotFoundException("Fixture document is a directory");
        }

        if (mode.indexOf('w') >= 0) {
            for (String segment : documentId.split("/")) {
                if (segment.startsWith(FAILED_WRITE_DIRECTORY_PREFIX)) {
                    throw new FileNotFoundException("Injected fixture write failure");
                }
            }
            return openForWrite(node);
        }
        awaitPendingWrite(documentId);
        byte[] snapshot;
        synchronized (lock) {
            snapshot = requireNodeLocked(documentId).content.clone();
        }
        return openForRead(snapshot);
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        requireSafeName(displayName);
        Node parent = requireNode(parentDocumentId);
        if (!parent.isDirectory()) {
            throw new FileNotFoundException("Destination parent is not a directory");
        }

        synchronized (lock) {
            String id = parentDocumentId + "/" + displayName;
            if (nodes.containsKey(id)) {
                throw new FileNotFoundException("Fixture document already exists");
            }
            String resolvedMime = DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType)
                    ? DocumentsContract.Document.MIME_TYPE_DIR
                    : "application/octet-stream";
            nodes.put(id, new Node(id, parentDocumentId, displayName, resolvedMime, new byte[0]));
            return id;
        }
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        synchronized (lock) {
            Node node = requireNodeLocked(documentId);
            if (node.parentId == null) {
                throw new FileNotFoundException("The fixture root cannot be deleted");
            }
            List<String> doomed = new ArrayList<>();
            for (String key : nodes.keySet()) {
                if (key.equals(documentId) || key.startsWith(documentId + "/")) {
                    doomed.add(key);
                }
            }
            for (String key : doomed) {
                nodes.remove(key);
            }
        }
    }

    @Override
    public String moveDocument(String documentId, String sourceParentDocumentId,
            String targetParentDocumentId) throws FileNotFoundException {
        synchronized (lock) {
            Node source = requireNodeLocked(documentId);
            if (source.parentId == null || !source.parentId.equals(sourceParentDocumentId)) {
                record("moveDocument rejected: " + documentId + " not inside " + sourceParentDocumentId);
                throw new FileNotFoundException(
                        "The moved document is not inside " + sourceParentDocumentId);
            }
            Node targetParent = requireNodeLocked(targetParentDocumentId);
            if (!targetParent.isDirectory()) {
                throw new FileNotFoundException("Move destination is not a directory");
            }
            String newId = targetParentDocumentId + "/" + source.name;
            if (nodes.containsKey(newId)) {
                throw new FileNotFoundException("Fixture document already exists at destination");
            }
            record("moveDocument source=" + documentId
                    + " parent=" + sourceParentDocumentId
                    + " target=" + targetParentDocumentId
                    + " newId=" + newId);

            List<String> subtree = new ArrayList<>();
            for (String key : nodes.keySet()) {
                if (key.equals(documentId) || key.startsWith(documentId + "/")) {
                    subtree.add(key);
                }
            }
            // Parents must be re-inserted before their children so lookups stay valid.
            Collections.sort(subtree, java.util.Comparator.comparingInt(id -> id.length()));
            for (String oldKey : subtree) {
                Node old = nodes.remove(oldKey);
                String updatedId = newId + oldKey.substring(documentId.length());
                String updatedParent;
                if (old.parentId == null) {
                    updatedParent = null;
                } else if (old.parentId.equals(documentId)) {
                    updatedParent = newId;
                } else {
                    updatedParent = newId + old.parentId.substring(documentId.length());
                }
                nodes.put(updatedId,
                        new Node(updatedId, updatedParent, old.name, old.mimeType, old.content));
            }
            record("moveDocument done -> " + newId);
            return newId;
        }
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        record("call() method=" + method);
        if ("dump-events".equals(method)) {
            Bundle dump = new Bundle();
            synchronized (EVENT_LOG) {
                dump.putString("events", String.join(" | ", EVENT_LOG));
            }
            return dump;
        }
        if ("kill-process".equals(method)) {
            // Lets a test simulate provider process death, then prove persisted grants survive it.
            Process.killProcess(Process.myPid());
        }
        // Everything else (android:createDocument, android:moveDocument, …) must keep
        // flowing into DocumentsProvider's own call dispatch.
        try {
            Bundle result = super.call(method, arg, extras);
            if ("android:moveDocument".equals(method)) {
                record("super.call(moveDocument) returned "
                        + (result == null
                                ? "null"
                                : "keys=" + result.keySet()
                                        + " extraUri=" + result.getParcelable(
                                                DocumentsContract.EXTRA_URI)));
            }
            return result;
        } catch (Throwable failure) {
            if ("android:moveDocument".equals(method)) {
                record("super.call(moveDocument) threw " + failure);
            }
            if (failure instanceof RuntimeException) {
                throw (RuntimeException) failure;
            }
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            throw new RuntimeException(failure);
        }
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        return !parentDocumentId.equals(documentId)
                && documentId.startsWith(parentDocumentId + "/");
    }

    private ParcelFileDescriptor openForWrite(Node node) throws FileNotFoundException {
        final ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException failure) {
            throw new FileNotFoundException("Could not create fixture pipe: " + failure);
        }
        final CountDownLatch latch = new CountDownLatch(1);
        pendingWrites.put(node.id, latch);
        Thread worker = new Thread(
                () -> {
                    try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                        byte[] chunk = new byte[8192];
                        int read;
                        while ((read = input.read(chunk)) != -1) {
                            buffer.write(chunk, 0, read);
                        }
                        // Store before signalling waiters so readers never observe stale bytes.
                        synchronized (lock) {
                            Node current = nodes.get(node.id);
                            if (current != null) {
                                current.content = buffer.toByteArray();
                            }
                        }
                    } catch (Throwable failure) {
                        writeFailures.put(node.id, failure);
                    } finally {
                        pendingWrites.remove(node.id, latch);
                        latch.countDown();
                    }
                },
                "nexora-saf-fixture-write");
        worker.setDaemon(true);
        worker.start();
        return pipe[1];
    }

    private ParcelFileDescriptor openForRead(byte[] content) throws FileNotFoundException {
        final ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException failure) {
            throw new FileNotFoundException("Could not create fixture pipe: " + failure);
        }
        Thread worker = new Thread(
                () -> {
                    try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                        output.write(content);
                        output.flush();
                    } catch (IOException ignored) {
                        // Reader side went away; nothing to report for a test fixture.
                    }
                },
                "nexora-saf-fixture-read");
        worker.setDaemon(true);
        worker.start();
        return pipe[0];
    }

    private void awaitPendingWrite(String documentId) throws FileNotFoundException {
        CountDownLatch latch = pendingWrites.get(documentId);
        if (latch == null) {
            return;
        }
        final boolean finished;
        try {
            finished = latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new FileNotFoundException(
                    "Interrupted while waiting for the fixture document write: " + interrupted);
        }
        if (!finished) {
            throw new FileNotFoundException(
                    "Timed out waiting for the fixture document write to finish");
        }
        Throwable failure = writeFailures.remove(documentId);
        if (failure != null) {
            throw new FileNotFoundException("Fixture document write failed: " + failure);
        }
    }

    private Node requireNode(String documentId) throws FileNotFoundException {
        synchronized (lock) {
            return requireNodeLocked(documentId);
        }
    }

    private Node requireNodeLocked(String documentId) throws FileNotFoundException {
        int slash = documentId.indexOf('/');
        String rootId = slash >= 0 ? documentId.substring(0, slash) : documentId;
        ensureRootLocked(rootId);
        Node node = nodes.get(documentId);
        if (node == null) {
            throw new FileNotFoundException("Fixture document does not exist");
        }
        return node;
    }

    private void ensureRootLocked(String rootId) throws FileNotFoundException {
        if (!rootId.startsWith(ROOT_ID_PREFIX)) {
            throw new FileNotFoundException("Invalid fixture root ID");
        }
        if (nodes.containsKey(rootId)) {
            return;
        }

        nodes.put(rootId, new Node(rootId, null, "Fixture Root",
                DocumentsContract.Document.MIME_TYPE_DIR, new byte[0]));
        addDirectory(rootId, "minecraftWorlds");
        addDirectory(rootId + "/minecraftWorlds", "World One");
        addDirectory(rootId + "/minecraftWorlds/World One", "db");
        addDirectory(rootId + "/minecraftWorlds/World One", "empty-folder");
        addFile(rootId + "/minecraftWorlds/World One", "level.dat", "level-data".getBytes());
        addFile(rootId + "/minecraftWorlds/World One/db", "000001.ldb", new byte[] {1, 2, 3, 4});
    }

    private void addDirectory(String parentId, String name) {
        String id = parentId + "/" + name;
        nodes.put(id, new Node(id, parentId, name,
                DocumentsContract.Document.MIME_TYPE_DIR, new byte[0]));
    }

    private void addFile(String parentId, String name, byte[] content) {
        String id = parentId + "/" + name;
        nodes.put(id, new Node(id, parentId, name, "application/octet-stream", content));
    }

    private Map<String, Object> documentValues(Node node) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(DocumentsContract.Document.COLUMN_DOCUMENT_ID, node.id);
        values.put(DocumentsContract.Document.COLUMN_DISPLAY_NAME, node.name);
        values.put(DocumentsContract.Document.COLUMN_MIME_TYPE, node.mimeType);
        values.put(DocumentsContract.Document.COLUMN_SIZE,
                node.isDirectory() ? 0L : (long) node.content.length);
        values.put(DocumentsContract.Document.COLUMN_LAST_MODIFIED, 0L);
        values.put(DocumentsContract.Document.COLUMN_FLAGS,
                node.isDirectory()
                        ? DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                                | DocumentsContract.Document.FLAG_SUPPORTS_DELETE
                                | DocumentsContract.Document.FLAG_SUPPORTS_MOVE
                        : DocumentsContract.Document.FLAG_SUPPORTS_WRITE
                                | DocumentsContract.Document.FLAG_SUPPORTS_DELETE
                                | DocumentsContract.Document.FLAG_SUPPORTS_MOVE);
        return values;
    }

    private void requireSafeName(String name) throws FileNotFoundException {
        if (name.trim().isEmpty()
                || ".".equals(name)
                || "..".equals(name)
                || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0) {
            throw new FileNotFoundException("Invalid fixture document name");
        }
    }

    private static void addProjectedRow(MatrixCursor cursor, Map<String, Object> values) {
        String[] columns = cursor.getColumnNames();
        Object[] row = new Object[columns.length];
        for (int index = 0; index < columns.length; index++) {
            row[index] = values.get(columns[index]);
        }
        cursor.addRow(row);
    }

    private static String[] projectionOrDefault(String[] projection, String[] defaults) {
        return projection != null ? projection.clone() : defaults;
    }

    public static final String AUTHORITY = "com.snowgemm.nexora.test.saf.fixture";
    private static final String ROOT_ID_PREFIX = "root-";
    private static final String FAILED_WRITE_DIRECTORY_PREFIX = "Nexora Failed-";
    private static final long AVAILABLE_BYTES = 128L * 1024 * 1024;

    private static final String[] ROOT_COLUMNS = {
        DocumentsContract.Root.COLUMN_ROOT_ID,
        DocumentsContract.Root.COLUMN_FLAGS,
        DocumentsContract.Root.COLUMN_TITLE,
        DocumentsContract.Root.COLUMN_DOCUMENT_ID,
        DocumentsContract.Root.COLUMN_MIME_TYPES,
        DocumentsContract.Root.COLUMN_AVAILABLE_BYTES
    };

    private static final String[] DOCUMENT_COLUMNS = {
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_FLAGS
    };

    public static Uri grantTree(Context providerContext, Context targetContext, int modeFlags) {
        if (modeFlags != Intent.FLAG_GRANT_READ_URI_PERMISSION
                && modeFlags != Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                && modeFlags != (Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) {
            throw new IllegalArgumentException("Unsupported grant mode " + modeFlags);
        }
        String rootId = ROOT_ID_PREFIX + UUID.randomUUID();
        Uri treeUri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, rootId);
        // UriGrantsManagerService only lets the *provider-owning* package grant access to
        // a MANAGE_DOCUMENTS-protected provider. A Context from the instrumented target
        // process carries the target's UID, so its grantUriPermission call is rejected
        // ("UID ... does not have permission to content://..."). Issue the grant from a
        // component that runs in the test APK's own process — the same pattern
        // SafDocumentGatewayInstrumentedTest uses for the cleanup authority — then wait
        // until the grant lands before persisting it on the target side.
        int grantFlags = modeFlags
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
        Intent grantIntent = new Intent(providerContext, SafUriGrantActivity.class);
        grantIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        grantIntent.putExtra(SafUriGrantActivity.EXTRA_TARGET_PACKAGE, targetContext.getPackageName());
        grantIntent.putExtra(SafUriGrantActivity.EXTRA_DOCUMENT_URI, treeUri.toString());
        grantIntent.putExtra(SafUriGrantActivity.EXTRA_GRANT_FLAGS, grantFlags);
        providerContext.startActivity(grantIntent);
        int pid = Process.myPid();
        int uid = Process.myUid();
        long deadline = SystemClock.elapsedRealtime() + 5_000L;
        while (targetContext.checkUriPermission(treeUri, pid, uid, modeFlags)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw new IllegalStateException("fixture tree grant did not complete for " + treeUri);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for fixture grant", interrupted);
            }
        }
        targetContext.getContentResolver().takePersistableUriPermission(treeUri, modeFlags);
        return treeUri;
    }
}
