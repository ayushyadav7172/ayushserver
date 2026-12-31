let files = [];
let uploadInProgress = false;
let selectedFiles = [];
let lastSelectedElement = null;
let currentPath = decodeURIComponent(window.location.pathname);
let currentSearchQuery = null;
let allowEditing = false;

let resizeTimer;
let listRequest = 0;
let loadingListing = false;
let listingError = "";
let historyIndex = 0;
let lastHistoryIndex = 0;

const TABLE_COLUMNS = [
  { sort: "default", label: "Name", className: "table-file-name" },
  { label: "Type", className: "table-file-type" },
  { sort: "modified", label: "Date modified", className: "table-file-date" },
  { sort: "size", label: "Size", className: "table-file-size" }
];

// The installed Android server generates small image/video thumbnails (Android 10+).
// Other types stay as icons rather than downloading their full contents.
const THUMBNAIL_EXTENSIONS = new Set([
  "jpg", "jpeg", "png", "gif", "bmp", "tga", "webp", "heic", "heif", "avif", "tiff", "tif", "ico",
  "mp4", "m4v", "mkv", "avi", "mov", "webm", "flv", "wmv", "ts", "m2ts", "mts", "3gp", "mpg",
  "mpeg", "vob", "ogv", "divx", "rmvb"
]);
const PREVIEW_LIMIT = 2;
const previewJobs = new Map();
let previewObserver = null;
let activePreviews = 0;

function previewsEnabled() {
  let control = document.getElementById("show-previews");
  return !!control && control.checked;
}

function onPreviewPreferenceChange(control) {
  localStorage.setItem("ayushserver-file-previews", control.checked ? "on" : "off");
  renderFileList();
}

function clearPreviewQueue() {
  if (previewObserver) previewObserver.disconnect();
  previewObserver = null;
  previewJobs.clear();
}

function scanVisiblePreviews() {
  if (!previewObserver) {
    for (let [slot, job] of previewJobs) {
      let r = slot.getBoundingClientRect();
      job.visible = r.bottom >= -120 && r.top <= window.innerHeight + 120;
    }
  }
  pumpPreviews();
}

function queuePreview(slot, file, path) {
  let ext = file.name.split(".").pop().toLowerCase();
  if (!previewsEnabled() || file.directory || !THUMBNAIL_EXTENSIONS.has(ext)) return;
  if (!previewObserver && "IntersectionObserver" in window) {
    previewObserver = new IntersectionObserver(entries => {
      for (let entry of entries) {
        let job = previewJobs.get(entry.target);
        if (job) job.visible = entry.isIntersecting;
      }
      pumpPreviews();
    }, { rootMargin: "120px 0px" });
  }
  previewJobs.set(slot, { path, visible: false, video: VIDEO_EXTENSIONS.has(ext) });
  if (previewObserver) previewObserver.observe(slot);
}

function pumpPreviews() {
  if (document.hidden || !previewsEnabled()) return;
  for (let [slot, job] of previewJobs) {
    if (activePreviews >= PREVIEW_LIMIT) return;
    if (!slot.isConnected || !job.visible) continue;
    previewJobs.delete(slot);
    if (previewObserver) previewObserver.unobserve(slot);
    activePreviews++;
    let img = document.createElement("img");
    img.className = "file-preview-img";
    img.alt = "";
    img.decoding = "async";
    let done = false;
    let timer;
    function finish(ok) {
      if (done) return;
      done = true;
      clearTimeout(timer);
      img.onload = img.onerror = null;
      activePreviews--;
      if (ok && slot.isConnected) {
        slot.classList.add("has-preview");
        if (job.video) slot.classList.add("is-video-preview");
      } else {
        // On unsupported/corrupt media, retain the original type icon. Never fetch the full file.
        img.removeAttribute("src");
        img.remove();
      }
      pumpPreviews();
    }
    img.onload = () => finish(true);
    img.onerror = () => finish(false);
    timer = setTimeout(() => finish(false), 25000);
    slot.appendChild(img);
    // Include only the authenticated server's existing thumbnail endpoint, not the file URL.
    img.src = "/api/file/thumbnail?path=" + encodeURIComponent(job.path);
  }
}

function createPreviewSlot(file, path, iconSize) {
  let slot = document.createElement("div");
  slot.className = "file-preview-slot";
  slot.appendChild(createFileTypeIcon(file, iconSize));
  queuePreview(slot, file, path);
  return slot;
}

const MEDIA_PLAYER_EXTENSIONS = new Set([
  "mp4", "m4v", "mkv", "avi", "mov", "webm", "flv", "wmv", "ts", "m2ts",
  "mts", "3gp", "mpg", "mpeg", "vob", "ogv", "divx", "rmvb",
  "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "ac3", "dts", "alac", "mka"
]);

function isMediaPlayerFile(path) {
  if (!path) return false;
  let ext = path.split(".").pop().toLowerCase();
  return MEDIA_PLAYER_EXTENSIONS.has(ext);
}

function getMediaPlayerUrl(href) {
  return "/shttps-static-public/player/index.html?path=" + encodeURIComponent(decodePath(href));
}

const EXTENSIONS_TO_STORE_UNCOMPRESSED = "mp3,aacmp3,aac,ogg,m4a,mp4,mkv,avi,mov,webm,flac,opus,jpg,jpeg,png,gif,webp,heic,heif,tiff,pdf,docx,xlsx,pptx,odt,ods,odp,epub,cbz,cbr,zip,rar,7z,gz,xz,bz2,tar.gz,tgz,apk,jar,war,ear,iso,dmg";

/** Percent-encodes every path segment, leaving the separators alone. */
function encodePath(path) {
  return path.split("/").map(encodeURIComponent).join("/");
}

/** The inverse of encodePath: an href from the listing back to a plain path. */
function decodePath(href) {
  return href.split("/").map(decodeURIComponent).join("/");
}

/** The <a> of every file item currently rendered, in display order. */
function listedFileItems() {
  return Array.from(document.querySelectorAll("#files-container .file-item-wrapper > a.file-item"));
}

/** Names of the items currently listed, to detect upload and paste conflicts. */
function listedFileNames() {
  return listedFileItems().map(a => extractFileOrFolderName(decodePath(a.getAttribute("href"))));
}

/** The view mode the user picked, or the best default this server can offer. */
function getViewMode() {
  let saved = localStorage.getItem("file-list-view-mode");
  if (saved === "grid" && !document.getElementById("radioGrid")) return "icons";
  return ["icons", "list", "table", "grid"].includes(saved) ? saved : "icons";
}

function setFileTheme(mode) {
  if (!["auto", "light", "dark"].includes(mode)) mode = "auto";
  document.documentElement.setAttribute("data-file-theme", mode);
  localStorage.setItem("ayushserver-file-theme", mode);
  let select = document.getElementById("file-theme");
  if (select) select.value = mode;
  let dark = mode === "dark" || (mode === "auto" && window.matchMedia("(prefers-color-scheme: dark)").matches);
  let meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.content = dark ? "#000000" : "#f4f6f7";
}

function getParentPath(path) {
  let parts = path.split("/").filter(Boolean);
  parts.pop();
  return parts.length ? "/" + parts.join("/") + "/" : "/";
}

function updateNavigation() {
  document.getElementById("back-button").disabled = historyIndex <= 0;
  document.getElementById("forward-button").disabled = historyIndex >= lastHistoryIndex;
  document.getElementById("up-button").disabled = currentPath === "/";
}
function goBack() { if (historyIndex > 0) history.back(); }
function goForward() { if (historyIndex < lastHistoryIndex) history.forward(); }
function goUp() { if (currentPath !== "/") loadPath(getParentPath(currentPath)); }

function getItemPath(file) {
  let path = currentPath + (currentPath.endsWith("/") ? "" : "/") +
    (file.relativePath || "") + file.name;
  return file.directory ? path + "/" : path;
}

function getFileType(file) {
  if (file.directory) return file.name === ".." ? "Parent folder" : "Folder";
  let ext = file.name.includes(".") ? file.name.split(".").pop().toLowerCase() : "";
  return ext ? ext.toUpperCase() + " file" : "File";
}

const FILE_ICON_PATHS = {
  parent: "M440-200h80v-406l184 184 56-58-280-280-280 280 56 58 184-184v406Z",
  folder: "M160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h240l80 80h320q33 0 56.5 23.5T880-640v400q0 33-23.5 56.5T800-160H160Z",
  video: "m160-800 80 160h120l-80-160h80l80 160h120l-80-160h80l80 160h120l-80-160h120q33 0 56.5 23.5T880-720v480q0 33-23.5 56.5T800-160H160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800Zm0 240v320h640v-320H160Z",
  audio: "M400-120q-66 0-113-47t-47-113q0-66 47-113t113-47q23 0 42.5 5.5T480-418v-422h240v160H560v400q0 66-47 113t-113 47Z",
  image: "M200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm0-80h560v-560H200v560Zm40-80h480L570-480 450-320l-90-120-120 160Zm-40 80v-560 560Z",
  archive: "m480-400 160-160-56-56-64 64v-168h-80v168l-64-64-56 56 160 160ZM200-120q-33 0-56.5-23.5T120-200v-499q0-14 4.5-27t13.5-24l50-61q11-14 27.5-21.5T250-840h460q18 0 34.5 7.5T782-811l50 61q9 11 13.5 24t4.5 27v499q0 33-23.5 56.5T760-120H200Zm16-600h528l-34-40H250l-34 40Zm-16 80v440h560v-440H200Z",
  code: "m320-240 56-56-184-184 184-184-56-56-240 240 240 240Zm320 0 240-240-240-240-56 56 184 184-184 184 56 56Z",
  file: "M240-80q-33 0-56.5-23.5T160-160v-640q0-33 23.5-56.5T240-880h320l240 240v480q0 33-23.5 56.5T720-80H240Zm280-520v-200H240v640h480v-440H520Z"
};

const IMAGE_EXTENSIONS = new Set(["jpg", "jpeg", "png", "gif", "bmp", "webp", "svg", "heic", "heif", "tga", "raw", "tiff", "ico"]);
const VIDEO_EXTENSIONS = new Set(["mp4", "m4v", "mkv", "avi", "mov", "webm", "flv", "wmv", "ts", "m2ts", "mts", "3gp", "mpg", "mpeg", "vob", "ogv", "divx", "rmvb"]);
const AUDIO_EXTENSIONS = new Set(["mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "ac3", "dts", "alac", "mka"]);
const ARCHIVE_EXTENSIONS = new Set(["zip", "rar", "7z", "gz", "xz", "bz2", "tar", "tgz", "apk", "jar", "war", "ear", "iso"]);
const CODE_EXTENSIONS = new Set(["js", "ts", "jsx", "tsx", "py", "java", "kt", "kts", "html", "css", "scss", "json", "xml", "md", "txt", "sh", "yml", "yaml", "sql", "c", "cpp", "h", "hpp", "rs", "go", "php", "log", "ini", "conf", "gradle", "properties"]);

function createSvgIcon(pathD, size = 18, className = "file-type-icon") {
  let svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("width", String(size));
  svg.setAttribute("height", String(size));
  svg.setAttribute("viewBox", "0 -960 960 960");
  svg.setAttribute("fill", "currentColor");
  svg.setAttribute("aria-hidden", "true");
  if (className) svg.classList.add(className);
  let path = document.createElementNS("http://www.w3.org/2000/svg", "path");
  path.setAttribute("d", pathD);
  svg.appendChild(path);
  return svg;
}

function createFileTypeIcon(file, size = 18) {
  let type = "file";
  let ext = file.name.includes(".") ? file.name.split(".").pop().toLowerCase() : "";
  if (file.name === "..") type = "parent";
  else if (file.directory) type = "folder";
  else if (VIDEO_EXTENSIONS.has(ext)) type = "video";
  else if (AUDIO_EXTENSIONS.has(ext)) type = "audio";
  else if (IMAGE_EXTENSIONS.has(ext)) type = "image";
  else if (ARCHIVE_EXTENSIONS.has(ext)) type = "archive";
  else if (["txt", "pdf", "doc", "docx", "odt", "rtf", "xls", "xlsx", "csv", "ppt", "pptx"].includes(ext)) type = "file";
  else if (CODE_EXTENSIONS.has(ext)) type = "code";
  let icon = createSvgIcon(FILE_ICON_PATHS[type], size);
  icon.classList.add("icon-" + type);
  return icon;
}

function renderPathBreadcrumbs(directoryPath) {
  let pathEl = document.getElementById("path");
  if (!pathEl) return;
  pathEl.innerHTML = "";

  let normalized = directoryPath || "/";
  if (!normalized.startsWith("/")) normalized = "/" + normalized;
  let segments = normalized.split("/").filter(Boolean);

  let homeBtn = document.createElement("button");
  homeBtn.type = "button";
  homeBtn.className = "path-crumb" + (segments.length === 0 ? " current" : "");
  homeBtn.title = "/";
  homeBtn.appendChild(createSvgIcon("M240-200h120v-240h240v240h120v-360L480-740 240-560v360Zm-80 80v-480l320-240 320 240v480H520v-240h-80v240H160Zm320-350Z", 16, ""));
  let homeLabel = document.createElement("span");
  homeLabel.textContent = "Home";
  homeBtn.appendChild(homeLabel);
  homeBtn.onclick = function () {
    loadPath("/");
  };
  pathEl.appendChild(homeBtn);

  let builtPath = "/";
  segments.forEach((seg, idx) => {
    let sep = document.createElement("span");
    sep.className = "path-sep";
    sep.textContent = "/";
    pathEl.appendChild(sep);

    builtPath += seg + "/";
    let target = builtPath;
    let btn = document.createElement("button");
    btn.type = "button";
    btn.className = "path-crumb" + (idx === segments.length - 1 ? " current" : "");
    btn.textContent = seg;
    btn.title = target;
    btn.onclick = function () {
      loadPath(target);
    };
    pathEl.appendChild(btn);
  });

  pathEl.scrollLeft = pathEl.scrollWidth;
  let title = segments.length === 0 ? "Shared files" : segments[segments.length - 1];
  document.getElementById("folder-title").textContent = title;
  document.title = title + " — AyushServer";
  let summary = document.getElementById("search-summary");
  summary.hidden = !currentSearchQuery;
  summary.textContent = currentSearchQuery ? "Search: " + currentSearchQuery : "";
}

function renderSidebar() {
  let locations = document.getElementById("location-links");
  let folders = document.getElementById("folder-links");
  locations.innerHTML = "";
  folders.innerHTML = "";
  function addLink(target, path, name, active, depth) {
    let a = document.createElement("a");
    a.className = "sidebar-link" + (active ? " active" : "");
    a.href = encodePath(path);
    a.title = path;
    if (active) a.setAttribute("aria-current", "location");
    if (depth) a.style.paddingLeft = (10 + Math.min(depth, 4) * 9) + "px";
    a.appendChild(createFileTypeIcon({name: name, directory: true}, 17));
    let text = document.createElement("span");
    text.textContent = name;
    a.appendChild(text);
    a.onclick = function (event) { event.preventDefault(); loadPath(path); };
    target.appendChild(a);
  }
  let parts = currentPath.split("/").filter(Boolean);
  addLink(locations, "/", "Shared files", parts.length === 0, 0);
  let path = "/";
  parts.forEach((part, index) => {
    path += part + "/";
    addLink(locations, path, part, index === parts.length - 1, index + 1);
  });
  let subfolders = files.filter(file => file.directory && file.name !== "..");
  subfolders.slice(0, 60).forEach(file => addLink(folders, getItemPath(file), file.name, false, 0));
  if (subfolders.length === 0 || subfolders.length > 60) {
    let note = document.createElement("p");
    note.className = "sidebar-note";
    note.textContent = subfolders.length === 0 ? (loadingListing ? "Loading…" : "No subfolders") : "More folders in the file pane";
    folders.appendChild(note);
  }
}

function updateStatus() {
  let items = files.filter(file => file.name !== "..");
  let folders = items.filter(file => file.directory).length;
  let count = document.getElementById("item-count");
  if (count) count.textContent = loadingListing ? "Loading…" : listingError ? "Could not load items" :
    folders + (folders === 1 ? " folder" : " folders") + " · " +
    (items.length - folders) + (items.length - folders === 1 ? " file" : " files");
  let selection = document.getElementById("selection-count");
  if (selection) selection.textContent = selectedFiles.length ? selectedFiles.length + " selected" : "";
}

function renderFileList() {
  let container = document.getElementById("files-container");
  clearPreviewQueue();
  container.innerHTML = "";
  let viewMode = getViewMode();
  container.dataset.viewMode = viewMode;
  if (viewMode === "table" && files.length) container.appendChild(createTableCaption());

  for (let file of files) {
    let path = getItemPath(file);
    let href = encodePath(path);
    let parent = file.name === "..";
    let fileItemWrapper = document.createElement("div");
    fileItemWrapper.className = "file-item-wrapper";
    let a = document.createElement("a");
    a.className = "file-item";
    a.dataset.directory = file.directory;
    a.dataset.parent = parent ? "true" : "false";
    a.href = href;
    a.title = file.relativePath ? file.relativePath + file.name : file.name;

    if (!deviceHasPointer && allowEditing && !parent) {
      let checkbox = document.createElement("input");
      checkbox.type = "checkbox";
      checkbox.className = "file-checkbox";
      checkbox.dataset.href = href;
      checkbox.setAttribute("aria-label", "Select " + file.name);
      checkbox.addEventListener("change", onCheckboxChange);
      checkbox.addEventListener("click", e => e.stopPropagation());
      fileItemWrapper.appendChild(checkbox);
    }

    a.addEventListener("click", onFileItemClick);
    if (deviceHasPointer) {
      a.addEventListener("contextmenu", e => {
        e.preventDefault();
        if (!parent) showContextMenu(e.clientX, e.clientY, href, file.directory);
      });
      a.addEventListener("dblclick", e => {
        e.preventDefault();
        onFileItemOpen(href, file.directory);
      });
    } else if (!parent) {
      onLongPress(a, e => showContextMenu(e.clientX, e.clientY, href, file.directory));
    }
    a.addEventListener("keydown", e => {
      if (e.key === "Enter") {
        e.preventDefault();
        onFileItemOpen(href, file.directory);
      } else if (e.key === " " && !parent) {
        e.preventDefault();
        toggleFileSelection(href, a, e);
      } else if (!parent && (e.key === "ContextMenu" || (e.shiftKey && e.key === "F10"))) {
        e.preventDefault();
        let rect = a.getBoundingClientRect();
        showContextMenu(rect.left, rect.bottom, href, file.directory);
      }
    });

    if (viewMode === "grid") appendGridCardContent(a, file, path);
    else if (viewMode === "table") appendTableRowContent(a, file);
    else {
      let div = document.createElement("div");
      div.className = viewMode === "icons" ? "icon-cell" : "list-cell";
      if (file.directory) div.classList.add("folder");
      if (viewMode === "icons") div.appendChild(createPreviewSlot(file, path, 52));
      else div.appendChild(createFileTypeIcon(file, 22));
      let nameSpan = document.createElement("span");
      nameSpan.className = "file-item-name";
      nameSpan.textContent = file.name === ".." ? "Parent folder" : file.name;
      div.appendChild(nameSpan);
      a.appendChild(div);
    }
    fileItemWrapper.appendChild(a);
    if (!parent) {
      let more = document.createElement("button");
      more.type = "button";
      more.className = "file-more";
      more.textContent = "⋯";
      more.title = "Actions for " + file.name;
      more.setAttribute("aria-label", more.title);
      more.addEventListener("click", e => {
        e.stopPropagation();
        let rect = more.getBoundingClientRect();
        showContextMenu(rect.left, rect.bottom, href, file.directory);
      });
      fileItemWrapper.appendChild(more);
    }
    container.appendChild(fileItemWrapper);
    setItemSelected(a, selectedFiles.includes(href));
  }
  let empty = document.getElementById("empty-state");
  let hasItems = files.some(file => file.name !== "..");
  empty.hidden = loadingListing || (hasItems && !listingError);
  empty.textContent = listingError ? "Could not load this folder. Use Refresh to try again." :
    currentSearchQuery ? "No files match this search." : "This folder is empty.";
  let dropHint = document.getElementById("drop-hint");
  if (dropHint) dropHint.style.display = !loadingListing && !listingError && !hasItems && allowEditing && deviceHasPointer ? "block" : "none";
  renderSidebar();
  updateButtonStates();
  scanVisiblePreviews();
}

/** The clickable header of the table view, one cell per sortable column. */
function createTableCaption() {
  let currentSort = localStorage.sort || "default";
  let reversed = localStorage.sortReversed === "true";
  let caption = document.createElement("div");
  caption.className = "table-caption";
  for (let column of TABLE_COLUMNS) {
    let cell = document.createElement(column.sort ? "button" : "span");
    cell.className = column.className;
    cell.textContent = column.label + (currentSort === column.sort ? (reversed ? " ↓" : " ↑") : "");
    if (column.sort) {
      cell.type = "button";
      cell.onclick = () => tableSortChange(column.sort);
    }
    caption.appendChild(cell);
  }
  return caption;
}

function appendGridCardContent(a, file, path) {
  a.classList.add("grid-card");
  let mediaWrapper = document.createElement("div");
  mediaWrapper.className = "grid-card-media";
  mediaWrapper.appendChild(createPreviewSlot(file, path, 56));
  a.appendChild(mediaWrapper);

  let fileNameOverlay = document.createElement("div");
  fileNameOverlay.textContent = file.name === ".." ? "Parent folder" : file.name;
  fileNameOverlay.classList.add("grid-file-name");
  a.appendChild(fileNameOverlay);
}

function appendTableRowContent(a, file) {
  let row = document.createElement("div");
  row.className = "table-row";
  let name = document.createElement("div");
  name.className = "table-file-name";
  name.appendChild(createFileTypeIcon(file, 20));
  let nameText = document.createElement("span");
  nameText.className = "table-file-name-text";
  nameText.textContent = file.name === ".." ? "Parent folder" : file.name;
  name.appendChild(nameText);
  row.appendChild(name);
  let type = document.createElement("div");
  type.className = "table-file-type";
  type.textContent = getFileType(file);
  row.appendChild(type);
  let modified = document.createElement("div");
  modified.className = "table-file-date";
  let date = new Date(file.modified);
  if (file.modified != null && !isNaN(date.getTime()) && file.name !== "..") modified.textContent = date.toLocaleString();
  row.appendChild(modified);
  let size = document.createElement("div");
  size.className = "table-file-size";
  if (!file.directory && file.length != null) size.textContent = file.length;
  row.appendChild(size);
  a.appendChild(row);
}

function tableSortChange(clickedSort) {
  let currentSort = localStorage.sort ? localStorage.sort : "default";
  let currentSortReversed = localStorage.sortReversed == "true";
  if (currentSort == clickedSort) {
    localStorage.sortReversed = !currentSortReversed;
  } else {
    localStorage.sort = clickedSort;
    localStorage.sortReversed = false;
  }
  loadPath(currentPath, currentSearchQuery);
}

function doUpload() {
  if (uploadInProgress || !allowEditing || loadingListing || listingError) return;
  let input = document.getElementById("files");
  input.click();
}

function onUploadFilesSelected(input) {
  if (input.files.length == 0) return;
  startFilesUpload(currentPath, input.files);
  input.value = null;
}

function startFilesUpload(basePath, files, relativePaths, emptyDirs) {
  if (uploadInProgress || !allowEditing || loadingListing || listingError) return;
  let formData = new FormData();
  let listed = listedFileNames();
  let conflicts = new Set();
  for (let i = 0; i < files.length; i++) {
    let file = files[i];
    let nameWithRelativePath = relativePaths != null ? relativePaths[i] : file.name;
    formData.append("files[]", file, nameWithRelativePath);
    //only the topmost element of an uploaded tree can clash with what is listed here
    let topLevelName = nameWithRelativePath.replace(/^\//, "").split("/")[0];
    if (listed.includes(topLevelName)) {
      conflicts.add(topLevelName);
    }
  }

  if (emptyDirs != null) {
    for (let i = 0; i < emptyDirs.length; i++) {
      formData.append("emptyDirs[]", emptyDirs[i]);
    }
  }

  if (conflicts.size > 0 &&
    !confirm("Do you want to owerride following items: " + Array.from(conflicts).join(", ") + "?")) {
    return;
  }

  let button = document.getElementById("upload-button");
  let textElement = button.querySelector(".button__text");
  let speedElement = button.querySelector(".button__speed");
  let progressElement = button.querySelector(".button__progress");
  let lastSpeedUpdateTime = new Date();
  let lastSpeedLoaded = 0;

  function showSpeed(text) {
    speedElement.textContent = text;
    speedElement.style.visibility = text ? "visible" : "hidden";
  }

  function formatSpeed(bytesPerSecond) {
    if (!isFinite(bytesPerSecond) || bytesPerSecond <= 0) return "";
    if (bytesPerSecond >= 1024 * 1024) {
      return (bytesPerSecond / (1024 * 1024)).toFixed(1) + " MB/s";
    }
    if (bytesPerSecond >= 1024) {
      return (bytesPerSecond / 1024).toFixed(1) + " KB/s";
    }
    return Math.max(bytesPerSecond, 1).toFixed(0) + " B/s";
  }

  function uploadFinished() {
    textElement.textContent = "Upload files";
    progressElement.classList.add('notransition');
    progressElement.style.width = "0%";
    progressElement.offsetHeight; // Trigger a reflow, flushing the CSS changes
    progressElement.classList.remove('notransition');
    showSpeed("");
    uploadInProgress = false;
  }

  textElement.textContent = "Uploading…";
  showSpeed("");

  let xhr = new XMLHttpRequest();

  xhr.upload.onprogress = function (event) {
    let now = new Date();
    let timeSinceUpdate = (now - lastSpeedUpdateTime) / 1000;
    if ((timeSinceUpdate >= 1) || event.loaded === event.total) {
      let bytesDiff = event.loaded - lastSpeedLoaded;
      let bytesPerSecond = timeSinceUpdate > 0 ? bytesDiff / timeSinceUpdate : 0;
      showSpeed(formatSpeed(bytesPerSecond));
      lastSpeedUpdateTime = now;
      lastSpeedLoaded = event.loaded;
    }
    progressElement.style.width = (event.loaded * 100 / event.total) + "%";
  };

  xhr.onload = function () {
    uploadFinished();
    if (xhr.status == 204) {
      setTimeout(() => {//wait for server to process files
        loadPath(basePath);
      }, 500);
    } else {
      alert('Error while uploading files: ' + xhr.status + ' ' + xhr.statusText + '\n' + xhr.responseText);
      loadPath(basePath);
    }
  };

  xhr.onerror = function () {
    uploadFinished();
    alert('Network error while uploading files. Please check your connection.');
    loadPath(basePath);
  };

  xhr.open("PUT", "/api/file/upload?path=" + encodeURIComponent(basePath));
  xhr.send(formData);
  uploadInProgress = true;
}

function onCheckboxChange(e) {
  let checkbox = e.currentTarget;
  let href = checkbox.dataset.href;
  let a = checkbox.closest(".file-item-wrapper").querySelector("a");
  let index = selectedFiles.indexOf(href);
  if (checkbox.checked) {
    if (index === -1) selectedFiles.push(href);
    a.classList.add("selected-item");
  } else {
    if (index > -1) selectedFiles.splice(index, 1);
    a.classList.remove("selected-item");
  }
  updateButtonStates();
}

function onFileItemOpen(href, isDirectory) {
  if (isDirectory) {
    let path = decodePath(href);
    if (path.endsWith("/../")) {
      let parts = path.split("/");
      parts.pop(); // remove empty string after trailing slash
      parts.pop(); // remove ".."
      parts.pop(); // remove current folder
      path = parts.join("/");
      if (!path.startsWith("/")) {
        path = "/" + path;
      }
      if (!path.endsWith("/")) {
        path = path + "/";
      }
    }
    loadPath(path);
  } else if (isMediaPlayerFile(href)) {
    window.location.href = getMediaPlayerUrl(href);
  } else {
    window.location.href = href;
  }
}

function clearAllSelections(options = {}) {
  let { clearDom = true, updateButtons = true } = options;
  if (clearDom) {
    listedFileItems().forEach(a => setItemSelected(a, false));
  }
  selectedFiles = [];
  lastSelectedElement = null;
  if (updateButtons) {
    updateButtonStates();
  }
}

function toggleFileSelection(href, a, e) {
  if (a.dataset.parent === "true") return;

  // Check for Ctrl/Cmd key (for multi-select toggle)
  let ctrlKey = e && (e.ctrlKey || e.metaKey);

  // Handle shift-click for range selection (only for pointer devices)
  if (deviceHasPointer && e && e.shiftKey && lastSelectedElement != null) {
    let items = listedFileItems();
    let startIndex = items.indexOf(lastSelectedElement);
    let endIndex = items.indexOf(a);
    if (startIndex != -1 && endIndex != -1) {
      if (startIndex > endIndex) {
        let tmp = startIndex;
        startIndex = endIndex;
        endIndex = tmp;
      }
      for (let i = startIndex; i <= endIndex; i++) {
        let elementA = items[i];
        if (elementA.dataset.parent === "true") continue;
        let elementHref = elementA.getAttribute("href");
        if (selectedFiles.indexOf(elementHref) === -1) {
          selectedFiles.push(elementHref);
          setItemSelected(elementA, true);
        }
      }
      lastSelectedElement = a;
      updateButtonStates();
      return;
    }
  }

  if (deviceHasPointer && !ctrlKey) {
    // Without Ctrl: clear all selections and select only this item
    clearAllSelections({ updateButtons: false });
    selectedFiles.push(href);
    setItemSelected(a, true);
  } else {
    // With Ctrl (or touch device): toggle this item
    let index = selectedFiles.indexOf(href);
    if (index > -1) {
      selectedFiles.splice(index, 1);
      setItemSelected(a, false);
    } else {
      selectedFiles.push(href);
      setItemSelected(a, true);
    }
  }
  lastSelectedElement = a;
  updateButtonStates();
}

/** Marks one file item selected or not, keeping its checkbox (touch UI) in step. */
function setItemSelected(a, selected) {
  a.classList.toggle("selected-item", selected);
  let checkbox = a.closest(".file-item-wrapper").querySelector(".file-checkbox");
  if (checkbox) checkbox.checked = selected;
}

function updateButtonStates() {
  let renameBtn = document.getElementById("rename-button");
  if (renameBtn) {
    let unavailable = !allowEditing || loadingListing || !!listingError;
    renameBtn.disabled = unavailable || selectedFiles.length !== 1;
    document.getElementById("cut-button").disabled = unavailable || selectedFiles.length === 0;
    document.getElementById("copy-button").disabled = unavailable || selectedFiles.length === 0;
    document.getElementById("delete-button").disabled = unavailable || selectedFiles.length === 0;
    let zipButton = document.getElementById("zip-button");
    zipButton.disabled = unavailable || selectedFiles.length === 0 || !sameParent(selectedFiles);
    zipButton.title = selectedFiles.length && !sameParent(selectedFiles) ? "Select items from one folder to download a ZIP" : "Download selected items as ZIP";
    let pasteBtn = document.getElementById("paste-button");
    let clipboardJson = sessionStorage.getItem("clipboard");
    let clipboard = clipboardJson ? JSON.parse(clipboardJson) : null;
    pasteBtn.disabled = unavailable || !clipboard || !clipboard.length;
    pasteBtn.querySelector("span").textContent = clipboard && clipboard.length ? "Paste " + clipboard.length : "Paste";
    document.querySelectorAll("#actionbar button").forEach(button => {
      if (!button.id || button.id === "upload-button" || button.id === "search-button") {
        button.disabled = loadingListing || (button.id !== "search-button" && !!listingError) || !allowEditing;
      }
    });
  }
  updateStatus();
}

function selectionGroups(paths) {
  let groups = new Map();
  paths.forEach(href => {
    let decoded = decodePath(href);
    let name = extractFileOrFolderName(decoded);
    if (!name || name === ".." || name === ".") return;
    let folder = getParentPath(decoded);
    if (!groups.has(folder)) groups.set(folder, []);
    groups.get(folder).push(name);
  });
  return groups;
}
function sameParent(paths) { return selectionGroups(paths).size === 1; }

function updateSearchButtonState() {
  let searchBtn = document.getElementById("search-button");
  if (!searchBtn) return;
  if (currentSearchQuery && currentSearchQuery.trim() !== "") {
    searchBtn.classList.add("toggled");
  } else {
    searchBtn.classList.remove("toggled");
  }
}

function updateScreenSizeAvareUI() {
  // Layout responds in CSS; avoid rebuilding files and losing selection on window resize.
  document.getElementById("view-mode").style.display = "flex";
}

async function onNewFolderClick() {
  if (!allowEditing || loadingListing || listingError) return;
  let name = prompt("Please enter new folder name", "New folder");
  if (name == null) return;
  try {
    await api("POST", "/api/file/new-folder", new URLSearchParams({ path: currentPath, name: name }));
  } catch (error) {
    alert("Can not create new folder \"" + name + "\": " + error.message);
  }
  loadPath(currentPath);
}

async function onNewFileClick() {
  if (!allowEditing || loadingListing || listingError) return;
  let name = prompt("Please enter new file name", "example.txt");
  if (name == null) return;
  let formData = new FormData();
  formData.append("files[]", new Blob(), name);
  try {
    await api("PUT", "/api/file/upload?path=" + encodeURIComponent(currentPath), formData);
  } catch (error) {
    alert("Can not create new file \"" + name + "\": " + error.message);
  }
  loadPath(currentPath);
}

async function onPasteClick() {
  if (!allowEditing || loadingListing || listingError) return;
  let clipboardAction = sessionStorage.getItem("clipboardAction");
  let clipboard = JSON.parse(sessionStorage.getItem("clipboard"));
  if (!clipboard || !clipboard.length) return;

  let listed = listedFileNames();
  let conflicts = clipboard.map(extractFileOrFolderName).filter(name => listed.includes(name));
  if (conflicts.length > 0 &&
    !confirm("Do you want to owerride following items: " + conflicts + "?")) {
    return;
  }

  try {
    await api("POST", "/api/file/move", {
      action: clipboardAction,
      path: currentPath,
      files: clipboard
    });
    if ("move" == clipboardAction) {
      sessionStorage.removeItem("clipboard");
      sessionStorage.removeItem("clipboardAction");
    }
  } catch (error) {
    alert("Can not process command: " + error.message);
  }
  loadPath(currentPath);
  updateButtonStates();
}

function extractFileOrFolderName(path) {
  let fileNameParts = path.split("/");
  let fileName = fileNameParts.pop();
  if (path.endsWith("/")) fileName = fileNameParts.pop();//second pop to get folder name
  return fileName;
}

async function onRenameClick(path = selectedFiles[0]) {
  if (!allowEditing || loadingListing || listingError || !path || extractFileOrFolderName(decodePath(path)) === "..") return;
  let filePath = decodePath(path);
  let fileName = extractFileOrFolderName(filePath);
  let name = prompt("Please enter new name", fileName);
  if (name == null) return;
  try {
    await api("POST", "/api/file/rename", new URLSearchParams({ path: filePath, name: name }));
  } catch (error) {
    alert("Can not rename file \"" + fileName + "\" to \"" + name + "\": " + error.message);
  }
  loadPath(currentPath);
}

function onPushToClipboardClick(action) {
  if (!allowEditing || loadingListing || listingError || !selectedFiles.length) return;
  sessionStorage.setItem("clipboard", JSON.stringify(selectedFiles.map(decodePath)));
  sessionStorage.setItem("clipboardAction", action);
  // Clear selections after copying/cutting
  clearAllSelections();
}

async function onDeleteClick(paths = selectedFiles) {
  if (!allowEditing || loadingListing || listingError || !paths.length) return;
  let groups = selectionGroups(paths);
  if (!groups.size || !confirm("Permanently delete " + paths.length + " selected item(s)?")) return;
  try {
    for (let [folder, names] of groups) {
      await api("DELETE", "/api/file/delete", { path: folder, files: names });
    }
  } catch (error) {
    alert("Error while deleting files: " + error.message);
  }
  loadPath(currentPath, currentSearchQuery);
}

function onZipClick(paths = selectedFiles) {
  if (loadingListing || listingError || !paths.length || !sameParent(paths)) return;
  let entry = selectionGroups(paths).entries().next().value;
  //instead of using xhr, we can use form submit to download file
  let form = document.createElement("form");
  form.setAttribute("method", "post");
  form.setAttribute("action", "/api/file/zip");
  form.setAttribute("target", "_blank");
  let fields = {
    path: entry[0],
    files: JSON.stringify(entry[1]),
    uncompressed: EXTENSIONS_TO_STORE_UNCOMPRESSED
  };
  for (let name in fields) {
    let hiddenField = document.createElement("input");
    hiddenField.setAttribute("type", "hidden");
    hiddenField.setAttribute("name", name);
    hiddenField.setAttribute("value", fields[name]);
    form.appendChild(hiddenField);
  }
  document.body.appendChild(form);
  form.submit();
  document.body.removeChild(form);

  // Clear selections after zip download
  clearAllSelections();
}

function onRefreshClick() {
  loadPath(currentPath, currentSearchQuery);
}

function onSearchClick() {
  if (currentSearchQuery && currentSearchQuery.trim() !== "") {
    loadPath(currentPath, null);
    return;
  }
  let searchQuery = prompt("Please enter search query. Use * for wildcard search. Example: *.jpg to search for all jpg files.");
  if (searchQuery == null || searchQuery.trim() == "") return;
  loadPath(currentPath, searchQuery);
}

async function loadPath(directoryPath, searchQuery = null, fromHistory = false) {
  let request = ++listRequest;
  clearAllSelections({ clearDom: false, updateButtons: false });
  currentPath = directoryPath;
  currentSearchQuery = searchQuery;
  files = [];
  loadingListing = true;
  listingError = "";
  updateSearchButtonState();
  let viewMode = getViewMode();
  let sort = viewMode === "grid" ? "gallery" : viewMode === "table" ? (localStorage.sort || "default") : "default";
  let sortReversed = viewMode === "table" && localStorage.sortReversed === "true";
  renderPathBreadcrumbs(directoryPath);
  if (!fromHistory) {
    let state = history.state;
    if (!state || !state.ayushFiles) {
      history.replaceState({ ayushFiles: true, path: directoryPath, search: searchQuery, index: historyIndex }, "", encodePath(directoryPath));
    } else if (state.path !== directoryPath || state.search !== searchQuery) {
      historyIndex++;
      lastHistoryIndex = historyIndex;
      history.pushState({ ayushFiles: true, path: directoryPath, search: searchQuery, index: historyIndex }, "", encodePath(directoryPath));
    }
  }
  updateNavigation();
  renderFileList();
  document.getElementById("loader").style.visibility = "visible";
  let query = new URLSearchParams({ path: directoryPath, sort: sort, "sort-reversed": sortReversed, search: searchQuery || "" });
  try {
    let result = await api("GET", "/api/file/list?" + query);
    if (request !== listRequest) return;
    if (!Array.isArray(result)) throw new Error("Invalid file listing");
    files = result;
  } catch (error) {
    if (request !== listRequest) return;
    listingError = error.message || "Unable to load";
    console.warn("File listing failed:", listingError);
  } finally {
    if (request === listRequest) {
      loadingListing = false;
      document.getElementById("loader").style.visibility = "hidden";
      renderFileList();
    }
  }
}

function onFileItemClick(e) {
  e.preventDefault();
  let a = e.currentTarget;
  let href = a.getAttribute("href");
  let isDirectory = a.dataset.directory == "true";
  
  if (e.ctrlKey && e.button === 0 && a.dataset.parent !== "true") {
    toggleFileSelection(href, a, e);
  } else if (deviceHasPointer) {
    // With pointer: single click selects, double click opens (handled by dblclick listener)
    toggleFileSelection(href, a, e);
  } else {
    // Without pointer: click opens file/folder
    onFileItemOpen(href, isDirectory);
  }
}

function viewModeChange(src) {
  localStorage.setItem("file-list-view-mode", src.value);
  loadPath(currentPath, currentSearchQuery);
}

function onPageResize() {
  smallScreen = window.innerWidth < SMALL_UI_MAX_SCREEN_SIZE;
  clearTimeout(resizeTimer);
  resizeTimer = setTimeout(updateScreenSizeAvareUI, 100);
}

let dragDepth = 0;

function dragEnterHandler(ev) {
  if (uploadInProgress || !allowEditing) return;
  if (!ev.dataTransfer || !Array.from(ev.dataTransfer.types || []).includes("Files")) return;
  dragDepth++;
  document.body.classList.add("drag-active");
}

function dragLeaveHandler(ev) {
  dragDepth = Math.max(0, dragDepth - 1);
  if (dragDepth === 0) {
    document.body.classList.remove("drag-active");
  }
}

function dropHandler(ev) {
  console.log("File(s) dropped");
  dragDepth = 0;
  document.body.classList.remove("drag-active");
  ev.stopPropagation();
  ev.preventDefault();
  if (uploadInProgress || !allowEditing) return;

  if (ev.dataTransfer.items) {
    processDroppedDataTransferItems([...ev.dataTransfer.items]);
  } else {
    let files = [];
    [...ev.dataTransfer.files].forEach((file, i) => {
      console.log(`… file[${i}].name = ${file.name}`);
      files.push(file);
    });
    if (files.length == 0) return;
    startFilesUpload(currentPath, files);
  }
}

async function processDroppedDataTransferItems(items) {
  let files = [];
  let relativePaths = [];
  let emptyDirs = [];
  let dirs = [];
  for (let i = 0; i < items.length; i++) {
    const item = items[i];
    if (item.kind === "file") {
      const entry = item.webkitGetAsEntry() || item.getAsEntry();
      if (entry) {
        if (entry.isDirectory) {
          dirs.push(entry);
        } else {
          const file = item.getAsFile();
          console.log(`… file[${i}].name = ${file.name}`);
          files.push(file);
          relativePaths.push(file.name);
        }
      } else {
        const file = item.getAsFile();
        console.log(`… file[${i}].name = ${file.name}`);
        files.push(file);
      }
    }
  }
  for (let i = 0; i < dirs.length; i++) {
    await readDirectoryFilesRecursively(dirs[i], files, relativePaths, emptyDirs);
  }
  if (files.length == 0) return;
  startFilesUpload(currentPath, files, relativePaths.length == files.length ? relativePaths : null, emptyDirs);
}

async function readDirectoryFilesRecursively(directory, files, relativePaths, emptyDirs, currentRelativePath = "") {
  const relativePath = currentRelativePath + "/" + directory.name;
  // readEntries() returns at most 100 entries per call; keep calling on the
  // same reader until it returns an empty batch to get the full listing
  const reader = directory.createReader();
  const entries = [];
  while (true) {
    const batch = await new Promise((resolve, reject) => {
      reader.readEntries(resolve, reject);
    });
    if (batch.length == 0) break;
    entries.push(...batch);
  }
  for (let i = 0; i < entries.length; i++) {
    const entry = entries[i];
    if (entry.isDirectory) {
      await readDirectoryFilesRecursively(entry, files, relativePaths, emptyDirs, relativePath);
    } else {
      const file = await new Promise((resolve, reject) => {
        entry.file(resolve, reject);
      });
      files.push(file);
      relativePaths.push(relativePath + "/" + file.name);
    }
  }
  if (entries.length == 0) {
    emptyDirs.push(relativePath);
  }
}

function dragOverHandler(ev) {
  ev.stopPropagation();
  ev.preventDefault();
  if (uploadInProgress || !allowEditing) {
    ev.dataTransfer.dropEffect = 'none';
    return;
  }
  ev.dataTransfer.dropEffect = 'copy';
}

function showContextMenu(x, y, href, isFolder) {
  if (loadingListing || listingError) return;
  let contextMenu = document.getElementById("context-menu");
  let extension = decodePath(href).split('.').pop().toLowerCase();
  if (extractFileOrFolderName(decodePath(href)) === "..") return;
  document.getElementById("mo-open").onclick = () => onFileItemOpen(href, isFolder);
  let isMedia = !isFolder && isMediaPlayerFile(href);
  let moPlayMedia = document.getElementById("mo-play-media");
  if (moPlayMedia) {
    moPlayMedia.style.display = isMedia ? "block" : "none";
    moPlayMedia.onclick = function () {
      window.location.href = getMediaPlayerUrl(href);
    };
  }
  //open in new tab
  let moOpenInNewTab = document.getElementById("mo-open-in-new-tab");
  moOpenInNewTab.onclick = function () {
    window.open(href, "_blank");
  }
  //edit as text
  let moEditAsText = document.getElementById("mo-edit-as-text");
  let nonEditableAsTextForSure = ["jpg", "jpeg", "png", "raw", "webp", "gif", "bmp", "tga", "avi", "mp4", "3gp", "mkv", "mov", "webm", "flv", "wmv", "ts", "m2ts", "mpg", "mpeg", "vob", "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "ac3", "dts", "zip", "apk", "exe", "pdf", "doc", "xls", "ppt", "rtf"].includes(extension);
  if (moEditAsText) {
    moEditAsText.style.display = (!allowEditing || isFolder || nonEditableAsTextForSure) ? "none" : "block";
    moEditAsText.onclick = function () {
      if (allowEditing) window.open(pageUrl("/shttps-static-public/text-editor/index.html?path=" + encodeURIComponent(decodePath(href)) + "&ui=explorer-1"), "_blank");
    };
  }
  let moRename = document.getElementById("mo-rename");
  if (moRename) {
    moRename.style.display = allowEditing ? "block" : "none";
    moRename.onclick = () => onRenameClick(href);
  }
  let moDelete = document.getElementById("mo-delete");
  if (moDelete) {
    moDelete.style.display = allowEditing ? "block" : "none";
    moDelete.onclick = () => onDeleteClick([href]);
  }

  //download
  let moDownload = document.getElementById("mo-download");
  moDownload.style.display = isFolder ? "none" : "block";
  moDownload.onclick = function () {
    let fileUrl = window.location.origin + href + "?download=true";
    window.open(fileUrl, "_blank");
  }
  //zip
  let moZip = document.getElementById("mo-zip");
  moZip.style.display = isFolder ? "block" : "none";
  moZip.onclick = function () {
    onZipClick([href]);
  }
  //copy link
  let moCopyLink = document.getElementById("mo-copy-link");
  moCopyLink.onclick = function () {
    let link = window.location.origin + href;
    let wasError = false;
    try {
      if (isSecureContext && navigator.clipboard) {
        navigator.clipboard.writeText(link);
      } else {
        let dummy = document.createElement("input");
        document.body.appendChild(dummy);
        dummy.value = link;
        dummy.select();
        document.execCommand("copy");
        document.body.removeChild(dummy);
      }
    } catch (error) {
      wasError = true;
      console.error("Can not copy link to clipboard");
      alert("Can not copy link to clipboard");
    }
    if (!wasError) {
      alert("Link copied to clipboard");
    }
  }

  displayContextMenu(x, y, contextMenu);
}

function onPageLoad() {
  // Prevent native context menu on mobile
  document.addEventListener('contextmenu', function(e) {
    e.preventDefault();
  });

  setupMainMenu({
    "mm-status": "/shttps-static-public/status/index.html",
    "mm-database": "/shttps-static-public/db-browser/index.html",
    "mm-screen": "/shttps-static-public/screen/index.html",
    //the page the web-auth middleware itself redirects an anonymous visitor to; the old
    ///shttps-pages/login/ is a route no build has ever registered and answered 404
    "mm-login": "/shttps-static-public/auth/",
    "mm-logout": onLogoutClick
  });

  allowEditing = document.getElementById("files") != null;
  let previewControl = document.getElementById("show-previews");
  if (previewControl) previewControl.checked = localStorage.getItem("ayushserver-file-previews") !== "off";
  document.addEventListener("visibilitychange", scanVisiblePreviews);
  // IntersectionObserver is available in modern and Windows 7-era Chromium; retain a scroll fallback.
  if (!("IntersectionObserver" in window)) {
    window.addEventListener("scroll", scanVisiblePreviews, { passive: true });
    window.addEventListener("resize", scanVisiblePreviews);
  }
  setFileTheme(localStorage.getItem("ayushserver-file-theme") || "auto");
  let colorPreference = window.matchMedia("(prefers-color-scheme: dark)");
  if (colorPreference.addEventListener) colorPreference.addEventListener("change", () => {
    if (document.getElementById("file-theme").value === "auto") setFileTheme("auto");
  });
  else if (colorPreference.addListener) colorPreference.addListener(() => {
    if (document.getElementById("file-theme").value === "auto") setFileTheme("auto");
  });
  updateScreenSizeAvareUI();
  let actionBar = document.getElementById("actionbar");
  if (actionBar) actionBar.style.display = "flex";
  let view = getViewMode();
  let radioId = {icons: "radioIcons", list: "radioList", table: "radioTable", grid: "radioGrid"}[view];
  document.getElementById(radioId).checked = true;
  document.getElementById("view-mode").style.visibility = "visible";
  document.querySelector(".file-pane").addEventListener("click", e => {
    if (!e.target.closest(".file-item-wrapper") && !e.target.closest(".table-caption")) clearAllSelections();
  });
  window.addEventListener("popstate", e => {
    if (!e.state || !e.state.ayushFiles) return;
    historyIndex = e.state.index;
    lastHistoryIndex = Math.max(lastHistoryIndex, historyIndex);
    loadPath(e.state.path, e.state.search, true);
  });

  history.replaceState(null, "", window.location.href);
  loadPath(currentPath);
}

async function onLogoutClick() {
  try {
    await api("POST", "/api/user/logout");
    window.location.href = "/";
  } catch (error) {
    alert("Error while logging out: " + error.message);
  }
}
