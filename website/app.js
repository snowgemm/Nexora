const repo="snowgemm/Nexora";
const channels=[{key:"stable",tag:"stable"},{key:"nightly",tag:"nightly"}];
const releasesUrl="https://github.com/"+repo+"/releases";
function date(value){return value?new Intl.DateTimeFormat(undefined,{dateStyle:"medium"}).format(new Date(value)):"—";}
async function load(channel){
 const response=await fetch("https://api.github.com/repos/"+repo+"/releases/tags/"+channel.tag,{headers:{Accept:"application/vnd.github+json"}});
 if(!response.ok){
  document.getElementById(channel.key+"-version").textContent=channel.key==="stable"?"Not published yet":"Release unavailable";
  document.getElementById(channel.key+"-date").textContent="—";
  document.querySelectorAll('[data-release="'+channel.key+'"]').forEach(link=>{link.href=releasesUrl;link.removeAttribute("download");});
  return false;
 }
 const release=await response.json();
 const assets=new Map((release.assets||[]).map(asset=>[asset.name,asset]));
 document.getElementById(channel.key+"-version").textContent=release.name||release.tag_name||"Latest build";
 document.getElementById(channel.key+"-date").textContent=date(release.published_at);
 document.querySelectorAll('[data-release="'+channel.key+'"]').forEach(link=>{
  const asset=assets.get(link.dataset.asset);
  link.href=asset?.browser_download_url||release.html_url;
  if(asset?.browser_download_url)link.setAttribute("download",asset.name);else link.removeAttribute("download");
 });
 return true;
}
(async()=>{
 const status=document.getElementById("release-status");
 const results=await Promise.all(channels.map(load));
 if(results[1])status.textContent=results[0]?"Stable and Nightly release information is up to date.":"Nightly is available. The first Stable release has not been published yet.";
 else status.textContent="Release details could not be loaded. Use the GitHub releases page.";
})();