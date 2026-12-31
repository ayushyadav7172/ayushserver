/* Browser smoke test: uses a temporary HTTP server and synthetic files only. */
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const http = require("node:http");
const { chromium } = require("playwright");
const web = path.resolve(process.env.WEBUI_DIR || "public/shttps-webui");
const screenshotDir = process.env.SCREENSHOT_DIR || "webui-test-screenshots";
const template = fs.readFileSync(path.join(web,"file-browser.html"),"utf8");
const calls = [];
let flags = {};
let delayPath = null;
let activeThumbs = 0, maxActiveThumbs = 0;
const mock = {
  "/": [
    {name:"DCIM",directory:true,modified:1735689600000},
    {name:"Documents",directory:true,modified:1735689600000},
    {name:"Music",directory:true,modified:1735689600000},
    {name:"Movies",directory:true,modified:1735689600000},
    {name:"Download",directory:true,modified:1735689600000},
    {name:"Projects",directory:true,modified:1735689600000},
    {name:"report #1.txt",directory:false,length:"21 KB",modified:1735689600000},
    {name:"holiday.mp4",directory:false,length:"820 MB",modified:1735689600000},
    {name:"cover #1.jpg",directory:false,length:"4 MB",modified:1735689600000},
    {name:"sample.mkv",directory:false,length:"72 MB",modified:1735689600000},
    {name:"mix.mp3",directory:false,length:"12 MB",modified:1735689600000},
    {name:"archive.zip",directory:false,length:"316 MB",modified:1735689600000},
    {name:"Very long filename to verify wrapping and text overflow.json",directory:false,length:"20 KB",modified:1735689600000}
  ],
  "/DCIM/":[{name:"..",directory:true},{name:"Camera",directory:true,modified:1735689600000},{name:"portrait.jpg",directory:false,length:"6 MB",modified:1735689600000}],
  "/Documents/":[{name:"..",directory:true},{name:"report #1.txt",directory:false,length:"9 KB",modified:1735689600000}],
  "/Music/":[{name:"..",directory:true}]
};
function render(html, data) {
  let previous;
  do {
    previous = html;
    html = html.replace(/\{\{([#^])([\w_]+)\}\}((?:(?!\{\{[#^/]).)*?)\{\{\/\2\}\}/gs,
      (_, type, key, inner) => (type === "#" ? !!data[key] : !data[key]) ? inner : "");
  } while (previous !== html);
  return html.replace(/\{\{(\w+)\}\}/g, (_,k)=>String(data[k] || ""));
}
const server = http.createServer(async (req,res)=>{
  const url = new URL(req.url,"http://localhost");
  let body = "";
  for await (const part of req) body += part;
  if (url.pathname.startsWith("/api/")) {
    calls.push({method:req.method,path:url.pathname,query:Object.fromEntries(url.searchParams),body});
    if (url.pathname === "/api/file/list") {
      const folder = url.searchParams.get("path");
      if (folder === delayPath) await new Promise(r=>setTimeout(r,400));
      const query = url.searchParams.get("search");
      const listing = query ? [{name:"report #1.txt",relativePath:"Documents/",directory:false,length:"9 KB",modified:1735689600000}] : mock[folder] || [{name:"..",directory:true}];
      res.writeHead(200,{"Content-Type":"application/json"}).end(JSON.stringify(listing));
      return;
    }
    if (url.pathname === "/api/file/thumbnail") {
      activeThumbs++;
      maxActiveThumbs = Math.max(maxActiveThumbs, activeThumbs);
      await new Promise(r=>setTimeout(r,150));
      activeThumbs--;
      if (url.searchParams.get("path").endsWith(".mkv")) {res.writeHead(415).end();return;}
      // A synthetic preview response, never a real user file.
      const video = /\.(mp4|mkv)$/i.test(url.searchParams.get("path"));
      const svg = '<svg xmlns="http://www.w3.org/2000/svg" width="240" height="150" viewBox="0 0 240 150"><rect width="240" height="150" fill="#7dc6e0"/><circle cx="185" cy="35" r="17" fill="#ffe27b"/><path d="M0 150V105L70 42l68 68 37-37 65 77Z" fill="'+(video?'#38597d':'#3f865d')+'"/><path d="M0 150 95 107 155 150Z" fill="#235c48"/></svg>';
      res.writeHead(200,{"Content-Type":"image/svg+xml","Cache-Control":"no-store"}).end(svg);return;
    }
    if (!flags.allowEditing && req.method !== "GET" && url.pathname !== "/api/file/zip") {res.writeHead(403).end("Read only");return;}
    res.writeHead(204).end();return;
  }
  if (url.pathname.startsWith("/shttps-static-public/")) {
    const file = path.join(web,decodeURIComponent(url.pathname));
    if (!fs.existsSync(file)) {res.writeHead(404).end();return;}
    const mime = {".js":"application/javascript",".css":"text/css",".html":"text/html",".png":"image/png"}[path.extname(file)] || "application/octet-stream";
    res.writeHead(200,{"Content-Type":mime}).end(fs.readFileSync(file));
    return;
  }
  res.writeHead(200,{"Content-Type":"text/html; charset=utf-8"}).end(render(template,flags));
});
const start = () => new Promise(resolve=>server.listen(0,"127.0.0.1",resolve));
const last = p=>calls.filter(x=>x.path===p).at(-1);
const eq=(a,b,msg)=>assert.equal(a,b,msg);
async function settle(page) {
  await page.waitForFunction(()=>typeof loadingListing!=="undefined" && !loadingListing && document.querySelector("#item-count").textContent !== "");
}
async function openPage(browser, base, opts, settings) {
  flags = settings;
  const context = await browser.newContext(opts);
  const page = await context.newPage();
  const errors=[];
  page.on("pageerror", e=>errors.push(e.message));
  await page.goto(base);
  await settle(page);
  return {page,context,errors};
}
async function overflow(page) {
  eq(await page.evaluate(()=> document.documentElement.scrollWidth <= innerWidth + 1),true,"horizontal page overflow");
}
async function theme(page, mode) {
  await page.selectOption("#file-theme",mode);
  const colors = await page.evaluate(()=>({bg:getComputedStyle(document.querySelector(".file-pane")).backgroundColor,fg:getComputedStyle(document.querySelector(".file-item")).color,icon:getComputedStyle(document.querySelector(".icon-folder")).color}));
  eq(colors.bg,mode==="dark"?"rgb(0, 0, 0)":"rgb(255, 255, 255)");
  assert.notEqual(colors.fg,colors.bg);
  assert.notEqual(colors.icon,colors.bg);
  const contrast = await page.evaluate(()=>{
    const rgb = value => value.match(/[\d.]+/g).slice(0,3).map(Number);
    const luminance = value => rgb(value).map(v=>v/255).map(v=>v <= .04045 ? v/12.92 : Math.pow((v+.055)/1.055,2.4)).reduce((total,v,i)=>total+v*[.2126,.7152,.0722][i],0);
    return Array.from(document.querySelectorAll(".menu-button, #actionbar .action-button:not(:disabled)")).filter(el=>el.getClientRects().length).map(el=>{
      const s=getComputedStyle(el), a=luminance(s.color), b=luminance(s.backgroundColor);
      return {label:el.textContent.trim(),ratio:(Math.max(a,b)+.05)/(Math.min(a,b)+.05)};
    });
  });
  for (const control of contrast) assert.ok(control.ratio>=4.5, mode+" contrast failed "+control.label+" "+control.ratio);
}
async function chooseView(page,id) {
  await page.locator('label[for="'+id+'"]').click();await settle(page);
}
async function dialog(page, action, text) {
  page.once("dialog",d=>text===false?d.dismiss():d.accept(text));
  await action();
  await settle(page);
}
async function run(){
  await start();
  const base="http://127.0.0.1:"+server.address().port;
  const executablePath=process.env.CHROME_PATH || undefined;
  const browser=await chromium.launch({headless:true,executablePath,args:["--no-sandbox"]});
  console.log("Chromium",browser.version());
  try{
    fs.mkdirSync(screenshotDir,{recursive:true});
    const desktop={viewport:{width:1366,height:768},colorScheme:"light"};
    const on={allowEditing:true,thumbnails_support:true,screenShare:true,dbConnected:true,needAuthBlock:true,hasUser:true,v:"test"};
    let {page,context,errors}=await openPage(browser,base,desktop,on);
    eq(await page.locator("#files-container").getAttribute("data-view-mode"),"icons");
    eq(await page.locator(".file-item-wrapper").count(),13);
    assert.match(await page.locator("#item-count").textContent(),/6 folders · 7 files/);
    await page.waitForFunction(()=>document.querySelectorAll(".file-preview-slot.has-preview").length === 2 && activePreviews === 0);
    eq(await page.locator('a.file-item[title="cover #1.jpg"] .has-preview').count(),1);
    eq(await page.locator('a.file-item[title="holiday.mp4"] .is-video-preview').count(),1);
    eq(await page.locator('a.file-item[title="sample.mkv"] img').count(),0);
    eq(await page.locator('a.file-item[title="sample.mkv"] .icon-video').isVisible(),true);
    assert.ok(calls.some(x=>x.path==="/api/file/thumbnail" && x.query.path==="/cover #1.jpg"));
    assert.ok(maxActiveThumbs<=2,"At most two concurrent thumbnail requests");
    eq(await page.locator('a.file-item[title="report #1.txt"] img').count(),0);
    await page.locator("#show-previews").uncheck();
    let before = calls.filter(x=>x.path==="/api/file/thumbnail").length;
    await page.locator("#refresh-button").click(); await settle(page);
    await page.waitForTimeout(400);
    eq(calls.filter(x=>x.path==="/api/file/thumbnail").length,before,"Disabled previews should not make requests");
    eq(await page.locator(".file-preview-img").count(),0);
    await page.reload();await settle(page);
    eq(await page.locator("#show-previews").isChecked(),false,"Preview preference persists");
    await page.locator("#show-previews").check();
    await page.waitForFunction(()=>document.querySelectorAll(".file-preview-slot.has-preview").length===2);
    for(const mode of ["light","dark"]){
      await theme(page,mode);await overflow(page);
      await page.waitForFunction(()=>document.querySelectorAll(".file-preview-slot.has-preview").length===2);
      await page.screenshot({path:path.join(screenshotDir,"desktop-icons-"+mode+".png"),fullPage:true});
      await chooseView(page,"radioTable");
      eq(await page.locator(".table-caption").count(),1);
      assert.match(await page.locator(".table-caption").textContent(),/Date modified/);
      await overflow(page);
      await page.screenshot({path:path.join(screenshotDir,"desktop-details-"+mode+".png"),fullPage:true});
      await chooseView(page,"radioList"); await overflow(page);
      await chooseView(page,"radioIcons");
    }
    await page.reload();await settle(page);
    eq(await page.locator("#file-theme").inputValue(),"dark","theme persisted");
    await chooseView(page,"radioIcons");
    await page.locator('a.file-item[title="DCIM"]').dblclick();await settle(page);
    eq(new URL(page.url()).pathname,"/DCIM/");
    await page.locator("#back-button").click();await settle(page);eq(new URL(page.url()).pathname,"/");
    await page.locator("#forward-button").click();await settle(page);eq(new URL(page.url()).pathname,"/DCIM/");
    await page.locator("#up-button").click();await settle(page);eq(new URL(page.url()).pathname,"/");
    await page.locator("#folder-links a").filter({hasText:"Documents"}).click();await settle(page);
    eq(new URL(page.url()).pathname,"/Documents/");
    await page.locator("#up-button").click();await settle(page);
    await page.locator('a.file-item[title="report #1.txt"]').click();
    eq(await page.locator("#rename-button").isEnabled(),true);
    await page.locator('a.file-item[title="holiday.mp4"]').click({modifiers:["Control"]});
    eq(await page.locator("#selection-count").textContent(),"2 selected");
    eq(await page.locator("#rename-button").isEnabled(),false);
    await page.locator("#copy-button").click();
    eq(await page.locator("#paste-button").isEnabled(),true);
    await page.locator("#folder-links a").filter({hasText:"Music"}).click();await settle(page);
    await page.locator("#paste-button").click();await settle(page);
    assert.deepEqual(JSON.parse(last("/api/file/move").body),{action:"copy",path:"/Music/",files:["/report #1.txt","/holiday.mp4"]});
    await page.locator("#up-button").click();await settle(page);
    const note=page.locator('a.file-item[title="report #1.txt"]');
    await note.click();
    await dialog(page,()=>page.locator("#rename-button").click(),"new report.txt");
    eq(new URLSearchParams(last("/api/file/rename").body).get("path"),"/report #1.txt");
    eq(new URLSearchParams(last("/api/file/rename").body).get("name"),"new report.txt");
    await dialog(page,()=>page.getByRole("button",{name:"New folder",exact:true}).click(),"test folder");
    eq(new URLSearchParams(last("/api/file/new-folder").body).get("name"),"test folder");
    await page.locator("#files").setInputFiles({name:"upload.txt",mimeType:"text/plain",buffer:Buffer.from("mock")});
    await page.waitForFunction(()=>typeof uploadInProgress!=="undefined" && !uploadInProgress);
    assert.match(last("/api/file/upload").body,/upload.txt/);
    await page.waitForTimeout(700);await settle(page);
    for(const mode of ["light","dark"]){
      await theme(page,mode);
      await note.click({button:"right"});
      eq(await page.locator("#mo-edit-as-text").isVisible(),true);
      eq(await page.locator("#mo-rename").isVisible(),true);
      eq(await page.locator("#mo-delete").isVisible(),true);
      await page.screenshot({path:path.join(screenshotDir,"desktop-menu-"+mode+".png"),fullPage:true});
      await page.evaluate(()=>hideContextMenu());
    }
    await dialog(page,()=>page.locator("#search-button").click(),"report");
    eq(await page.locator(".file-item-wrapper").count(),1);
    await page.locator("a.file-item").click();
    await dialog(page,()=>page.locator("#delete-button").click());
    assert.deepEqual(JSON.parse(last("/api/file/delete").body),{path:"/Documents/",files:["report #1.txt"]});
    await page.locator("#search-button").click();await settle(page);
    await chooseView(page,"radioGrid");
    // Thumbnail fetch is lazy and may begin after the listing's render promise resolves.
    await page.waitForFunction(() => document.querySelectorAll(".file-preview-slot.has-preview").length===2);
    assert.ok(calls.some(x=>x.path==="/api/file/thumbnail"));
    await chooseView(page,"radioIcons");
    // Race: a slow earlier directory response must not replace the current folder.
    delayPath="/DCIM/";
    await page.evaluate(()=> { loadPath("/DCIM/"); loadPath("/Documents/"); });
    await settle(page);await page.waitForTimeout(500);
    eq(new URL(page.url()).pathname,"/Documents/");
    eq(await page.locator('a.file-item[title="report #1.txt"]').count(),1);
    delayPath=null;
    assert.deepEqual(errors,[]);await context.close();

    // Read-only: no editing controls, including editor, and no optional menus/gallery.
    const off={allowEditing:false,thumbnails_support:false,screenShare:false,dbConnected:false,v:"test"};
    ({page,context,errors}=await openPage(browser,base,desktop,off));
    eq(await page.locator("#actionbar,#files,#mo-edit-as-text,#mo-rename,#mo-delete,#mm-screen,#mm-database,#radioGrid,#show-previews").count(),0);
    for(const mode of ["light","dark"]){
      await theme(page,mode);await overflow(page);
      await page.locator('a.file-item[title="report #1.txt"]').click({button:"right"});
      eq(await page.locator("#mo-download").isVisible(),true);
      eq(await page.locator("#mo-copy-link").isVisible(),true);
      await page.evaluate(()=>hideContextMenu());
      await page.screenshot({path:path.join(screenshotDir,"readonly-"+mode+".png"),fullPage:true});
    }
    eq(await page.locator("#file-theme").inputValue(),"dark");
    await page.evaluate(()=> { localStorage.setItem("file-list-view-mode","grid"); });
    await page.reload();await settle(page);eq(await page.locator("#files-container").getAttribute("data-view-mode"),"icons");
    assert.deepEqual(errors,[]);await context.close();

    // Touch viewport, both themes, select via checkboxes and open via tap.
    const mobile={viewport:{width:390,height:844},isMobile:true,hasTouch:true,deviceScaleFactor:1,colorScheme:"dark"};
    ({page,context,errors}=await openPage(browser,base,mobile,on));
    eq(await page.locator(".folder-sidebar").isVisible(),false);
    for(const mode of ["light","dark"]){
      await theme(page,mode);await overflow(page);
      await page.waitForFunction(()=>document.querySelectorAll(".file-preview-slot.has-preview").length>=1);
      await page.screenshot({path:path.join(screenshotDir,"mobile-icons-"+mode+".png"),fullPage:true});
      await chooseView(page,"radioTable");await overflow(page);
      await chooseView(page,"radioIcons");
    }
    await page.locator('input.file-checkbox[data-href="/report%20%231.txt"]').check();
    eq(await page.locator("#rename-button").isVisible(),true);
    await page.locator('button[aria-label="Actions for report #1.txt"]').tap();
    eq(await page.locator("#mo-edit-as-text").isVisible(),true);
    await page.evaluate(()=>hideContextMenu());
    await page.locator('a.file-item[title="DCIM"]').tap();await settle(page);
    eq(new URL(page.url()).pathname,"/DCIM/");
    eq(await page.locator('a.file-item[data-parent="true"]').count(),1);
    eq(await page.locator('a.file-item[data-parent="true"]').locator("..").locator(".file-checkbox").count(),0);
    assert.deepEqual(errors,[]);await context.close();
    console.log("PASS: desktop light/dark icons/list/details/gallery, navigation history, selection, permissions, mock mutations, recursive search, stale response, mobile light/dark and touch, image/video preview success, unsupported fallback, two-request limit and persistent preview toggle");
  }finally{await browser.close();server.close();}
}
run().catch(error=>{console.error(error);server.close();process.exitCode=1;});
