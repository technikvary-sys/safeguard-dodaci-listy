const STORAGE_KEY = "safeguard_dl_app_v4";
const DRAFT_KEY = "safeguard_dl_draft_v1";
const MONTH_NAMES = ["Leden","Únor","Březen","Duben","Květen","Červen","Červenec","Srpen","Září","Říjen","Listopad","Prosinec"];
const isAndroid = !!(window.AndroidApp && AndroidApp.saveData);
const FIREBASE_CONFIG = {
  apiKey: "AIzaSyCpMAViMn52Xj_oHyfssFLuPT9STAvY_Ts",
  authDomain: "safeguard-dodaci-listy.firebaseapp.com",
  projectId: "safeguard-dodaci-listy",
  storageBucket: "safeguard-dodaci-listy.firebasestorage.app",
  messagingSenderId: "830566660610",
  appId: "1:830566660610:web:684d4550ab9075b17a851b"
};

let expandedHistMonths = new Set();
let fbApp = null, fbAuth = null, fsDb = null, fbUser = null;
let unsubConfig = null, unsubNotes = null;
let previewNoteRef = null;

function defaultData() {
  return {
    settings: {
      companyName:"SAFEGUARD SERVICE, a.s.", companyAddress:"Nádražní 316, 357 35 Chodov",
      companyIco:"25241303", companyDic:"CZ25241303", showDic:false,
      companyContact:"roman.bilsky@safeguard.cz",
      defaultExpedoval:"", supplierSignature:"", companyLogo:"",
      noteTemplates:[
        "Pravidelná kontrola a servis EZS",
        "Výměna záložního akumulátoru",
        "Předáno zákazníkovi bez závad, zaškolena obsluha",
        "Servisní výjezd"
      ]
    },
    materials: [
      {id:"m1",name:"Kabel SYKFY 4x2x0,5",unit:"m",price:"",code:"KAB-01",fav:false},
      {id:"m2",name:"Kabel UTP Cat5e PVC",unit:"m",price:"",code:"KAB-02",fav:false},
      {id:"m3",name:"Detektor pohybu PIR EZS",unit:"ks",price:"",code:"EZS-01",fav:false},
      {id:"m4",name:"Magnetický kontakt dveřní",unit:"ks",price:"",code:"EZS-02",fav:false},
      {id:"m5",name:"Akumulátor záložní 12V 7Ah",unit:"ks",price:"",code:"AKU-01",fav:false},
      {id:"m6",name:"IP kamera venkovní 4MPx",unit:"ks",price:"",code:"CCTV-01",fav:false},
      {id:"m7",name:"Drobný instalační a spojovací materiál",unit:"kpl",price:"",code:"MAT-01",fav:false},
      {id:"m8",name:"Montážní a servisní práce technika",unit:"hod",price:"",code:"PRA-01",fav:false},
      {id:"m9",name:"Dopravné",unit:"km",price:"",code:"DOP-01",fav:false}
    ],
    customers: [], notes: [], _cloudMigrated: false
  };
}
let db = defaultData(), currentNote = null;

const todayISO = () => {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,"0")}-${String(d.getDate()).padStart(2,"0")}`;
};
const getCutoff30ISO = () => {
  const d = new Date();
  d.setDate(d.getDate() - 30);
  return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,"0")}-${String(d.getDate()).padStart(2,"0")}`;
};
const formatDateCz = iso => { if(!iso) return ""; const p = iso.split("-"); return p.length===3 ? `${+p[2]}.${+p[1]}.${p[0]}` : iso; };
const hasPrice = v => v !== "" && v !== null && v !== undefined && !isNaN(Number(v));
const round2 = n => Math.round((Number(n)||0)*100)/100;
const fmtKc = n => (Number(n)||0).toLocaleString("cs-CZ",{minimumFractionDigits:2,maximumFractionDigits:2})+" Kč";
const fmtNum = n => { const x=Number(n)||0; return Number.isInteger(x)?String(x):x.toLocaleString("cs-CZ",{maximumFractionDigits:2}); };
const esc = s => String(s||"").replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;").replace(/"/g,"&quot;");
const cleanObj = o => JSON.parse(JSON.stringify(o));

function persistLocalOnly() {
  if (!isAndroid) return;
  const j = JSON.stringify(db);
  try { localStorage.setItem(STORAGE_KEY, j); } catch(_){}
  if (window.AndroidApp && AndroidApp.saveData) AndroidApp.saveData(j);
}

function persist(syncConfigToCloud = true) {
  persistLocalOnly();
  if (syncConfigToCloud) cloudSaveConfig();
}

function saveDraft() {
  if (!currentNote) return;
  syncEditorToNote();
  try { localStorage.setItem(DRAFT_KEY, JSON.stringify(currentNote)); } catch(_){}
}

function loadDatabase() {
  if (!isAndroid) { db = defaultData(); return; }
  let raw = (window.AndroidApp && AndroidApp.loadData) ? AndroidApp.loadData() : "";
  if (!raw) { try { raw = localStorage.getItem(STORAGE_KEY)||""; } catch(_){} }
  if (raw) {
    try {
      const p = JSON.parse(raw);
      db = {...defaultData(), ...p, settings:{...defaultData().settings, ...(p.settings||{})}};
      if (db.settings.companyContact === "Tel.: +420 353 332 858 • safeguard@safeguard.cz") {
        db.settings.companyContact = "roman.bilsky@safeguard.cz";
        persistLocalOnly();
      }
    } catch(_){ db = defaultData(); }
  }
}

function loadScript(src) {
  return new Promise((resolve, reject) => {
    const s = document.createElement("script");
    s.src = src; s.async = true; s.onload = resolve; s.onerror = reject;
    document.head.appendChild(s);
  });
}

function updateCloudUi(state, detail) {
  const badge = document.getElementById("cloudBadge");
  const statusBox = document.getElementById("cloudStatusBox");
  const loginBox = document.getElementById("cloudLoginBox");
  const loggedBox = document.getElementById("cloudLoggedBox");
  if (!badge) return;
  badge.classList.remove("online", "offline");
  if (state === "online" && fbUser) {
    badge.classList.add("online");
    badge.textContent = "☁️ Online";
    if (statusBox) statusBox.innerHTML = `Přihlášeno jako: <strong>${esc(fbUser.email)}</strong><br/>Synchronizace v reálném čase aktivní.`;
    if (loginBox) loginBox.style.display = "none";
    if (loggedBox) loggedBox.style.display = "block";
  } else if (state === "offline") {
    badge.classList.add("offline");
    badge.textContent = "☁️ Offline";
    if (statusBox) statusBox.innerHTML = detail || "Cloud není dostupný (offline režim).";
    if (loginBox) loginBox.style.display = fbUser ? "none" : "block";
    if (loggedBox) loggedBox.style.display = fbUser ? "block" : "none";
  } else {
    badge.textContent = "☁️ Nepřihlášeno";
    if (statusBox) statusBox.innerHTML = detail || "Pro živou synchronizaci se přihlaste účtem z Firebase.";
    if (loginBox) loginBox.style.display = "block";
    if (loggedBox) loggedBox.style.display = "none";
  }
}

function handleCloudBadgeClick() {
  if (!isAndroid && !fbUser) { document.getElementById("loginGate").classList.add("open"); return; }
  switchTab("settings", document.querySelector('[data-tab="settings"]'));
}

async function initFirebase() {
  updateCloudUi(navigator.onLine ? "signedout" : "offline", navigator.onLine ? "Připojuji se ke cloudu..." : "Bez připojení k internetu.");
  if (!isAndroid) {
    loadScript("https://cdn.jsdelivr.net/npm/fflate@0.8.3/umd/index.js").catch(()=>{});
  }
  try {
    await loadScript("https://www.gstatic.com/firebasejs/10.14.1/firebase-app-compat.js");
    await Promise.all([
      loadScript("https://www.gstatic.com/firebasejs/10.14.1/firebase-auth-compat.js"),
      loadScript("https://www.gstatic.com/firebasejs/10.14.1/firebase-firestore-compat.js")
    ]);
    fbApp = firebase.initializeApp(FIREBASE_CONFIG);
    fbAuth = firebase.auth();
    fsDb = firebase.firestore();
    try { await fsDb.enablePersistence({ synchronizeTabs: true }); } catch(_){}

    fbAuth.onAuthStateChanged(async user => {
      fbUser = user || null;
      stopCloudListeners();
      if (fbUser) {
        if (!isAndroid) {
          document.getElementById("loginGate").classList.remove("open");
          document.getElementById("appShell").style.display = "block";
        }
        updateCloudUi("online");
        await startCloudSync();
      } else {
        if (!isAndroid) {
          db = defaultData();
          newDeliveryNote();
          document.getElementById("appShell").style.display = "none";
          document.getElementById("loginGate").classList.add("open");
        }
        updateCloudUi("signedout");
      }
    });
  } catch (e) {
    updateCloudUi("offline", "Cloud je momentálně nedostupný (pracujete lokálně offline).");
    if (!isAndroid) {
      const errEl = document.getElementById("loginGateErr");
      errEl.textContent = "Nepodařilo se načíst Firebase. Zkontrolujte připojení k internetu.";
      errEl.style.display = "block";
    }
  }
}

function stopCloudListeners() {
  if (unsubConfig) { try { unsubConfig(); } catch(_){} unsubConfig = null; }
  if (unsubNotes) { try { unsubNotes(); } catch(_){} unsubNotes = null; }
}

async function startCloudSync() {
  if (!fsDb || !fbUser) return;
  const configRef = fsDb.collection("safeguard").doc("config");
  const notesCol = fsDb.collection("notes");

  try {
    const snap = await configRef.get();
    if (!snap.exists && isAndroid) {
      await configRef.set({
        settings: cleanObj(db.settings), materials: cleanObj(db.materials),
        customers: cleanObj(db.customers), updatedAt: Date.now()
      });
      for (const n of db.notes) {
        if (n && n.id) await notesCol.doc(n.id).set({ ...cleanObj(n), updatedAt: Date.now() });
      }
      db._cloudMigrated = true;
      persistLocalOnly();
    } else if (isAndroid && !db._cloudMigrated && db.notes.length > 0) {
      const existingSnap = await notesCol.get();
      const cloudIds = new Set();
      existingSnap.forEach(d => cloudIds.add(d.id));
      for (const n of db.notes) {
        if (n && n.id && !cloudIds.has(n.id)) await notesCol.doc(n.id).set({ ...cleanObj(n), updatedAt: Date.now() });
      }
      db._cloudMigrated = true;
      persistLocalOnly();
    } else if (snap.exists && isAndroid && !db._cloudMigrated) {
      db._cloudMigrated = true;
      persistLocalOnly();
    }
  } catch (e) { console.warn("Cloud init sync warning:", e); }

  unsubConfig = configRef.onSnapshot(snap => {
    if (!snap.exists || snap.metadata.hasPendingWrites) return;
    const data = snap.data() || {};
    if (data.settings) db.settings = { ...defaultData().settings, ...data.settings };
    if (Array.isArray(data.materials)) db.materials = data.materials;
    if (Array.isArray(data.customers)) db.customers = data.customers;
    persistLocalOnly();
    renderNoteChips(); renderSupSigPreviews(); renderLogoPreview();
    if (document.getElementById("view-materials").classList.contains("active")) renderMaterials();
    if (document.getElementById("view-settings").classList.contains("active")) renderSettings();
  });

  unsubNotes = notesCol.onSnapshot(snap => {
    const arr = [];
    snap.forEach(doc => { const d = doc.data(); if (d && d.id) arr.push(d); });
    db.notes = sortNotesNewest(arr);
    persistLocalOnly();
    if (document.getElementById("view-history").classList.contains("active")) {
      populateHistoryMonths();
      renderHistory();
    }
  });
}

function cloudSaveConfig() {
  if (!fsDb || !fbUser) return;
  fsDb.collection("safeguard").doc("config").set({
    settings: cleanObj(db.settings), materials: cleanObj(db.materials),
    customers: cleanObj(db.customers), updatedAt: Date.now()
  }).catch(()=>{});
}

function cloudSaveNote(noteObj) {
  if (!fsDb || !fbUser || !noteObj || !noteObj.id) return;
  fsDb.collection("notes").doc(noteObj.id).set({ ...cleanObj(noteObj), updatedAt: Date.now() }).catch(()=>{});
}

function cloudDeleteNote(id) {
  if (!fsDb || !fbUser || !id) return;
  fsDb.collection("notes").doc(id).delete().catch(()=>{});
}

async function doSignIn(email, pass, errEl) {
  errEl.style.display = "none";
  if (!fbAuth) { errEl.textContent = "Firebase se ještě načítá nebo nejste online."; errEl.style.display = "block"; return; }
  try { await fbAuth.signInWithEmailAndPassword(email.trim(), pass); }
  catch (e) { errEl.textContent = "Nesprávný e-mail nebo heslo."; errEl.style.display = "block"; }
}
const loginFromGate = () => doSignIn(gateEmail.value, gatePass.value, loginGateErr);
const loginFromSettings = () => doSignIn(cloudEmail.value, cloudPass.value, cloudLoginErr);
const logoutFirebase = () => { if (fbAuth) fbAuth.signOut(); };

function emptyNoteTemplate() {
  return {
    id:"dl_"+Date.now(), date:todayISO(), pco:"",
    customer:{ico:"",name:"",address:"",dic:"",email:""}, items:[], spz:"",
    expedoval:db.settings.defaultExpedoval||"", prevzal:"", handoverDate:todayISO(),
    note:"", includeSupplierSig:true, signature:""
  };
}

function newDeliveryNote() { currentNote = emptyNoteTemplate(); fillEditorFromNote(); }

function confirmNewDeliveryNote() {
  syncEditorToNote();
  const hasWork = currentNote.items.length > 0 || currentNote.customer.name || currentNote.customer.ico ||
    currentNote.pco || currentNote.note || currentNote.signature || currentNote.prevzal;
  if (hasWork && !confirm("Opravdu začít nový prázdný dodací list? Neuložené změny v aktuálním listu se ztratí.")) return;
  try { localStorage.removeItem(DRAFT_KEY); } catch(_){}
  newDeliveryNote();
}

function loadDraftOrNew() {
  try {
    const raw = localStorage.getItem(DRAFT_KEY);
    if (raw) {
      const d = JSON.parse(raw);
      if (d && typeof d === "object") {
        const def = emptyNoteTemplate();
        currentNote = { ...def, ...d, customer:{...def.customer, ...(d.customer||{})}, items:Array.isArray(d.items) ? d.items : [] };
        fillEditorFromNote();
        return;
      }
    }
  } catch(_){}
  newDeliveryNote();
}

function fillEditorFromNote() {
  dlDate.value = currentNote.date; dlPco.value = currentNote.pco || currentNote.orderNum || "";
  custIco.value = currentNote.customer.ico || ""; custName.value = currentNote.customer.name || "";
  custAddress.value = currentNote.customer.address || ""; custDic.value = currentNote.customer.dic || "";
  custEmail.value = currentNote.customer.email || "";
  dlSpz.value = currentNote.spz; dlExpedoval.value = currentNote.expedoval;
  dlPrevzal.value = currentNote.prevzal; dlHandoverDate.value = currentNote.handoverDate;
  dlNote.value = currentNote.note; dlIncludeSupSig.checked = currentNote.includeSupplierSig !== false;
  renderSupSigPreviews(); renderCustSigPreview(); renderNoteChips(); renderNoteItems();
}

function syncEditorToNote() {
  currentNote.date = dlDate.value; currentNote.pco = dlPco.value.trim();
  currentNote.customer = {
    ico:custIco.value.trim(), name:custName.value.trim(),
    address:custAddress.value.trim(), dic:custDic.value.trim(), email:custEmail.value.trim()
  };
  currentNote.spz = dlSpz.value.trim(); currentNote.expedoval = dlExpedoval.value.trim();
  currentNote.prevzal = dlPrevzal.value.trim(); currentNote.handoverDate = dlHandoverDate.value;
  currentNote.note = dlNote.value.trim(); currentNote.includeSupplierSig = dlIncludeSupSig.checked;
}

function renderNoteChips() {
  const list = Array.isArray(db.settings.noteTemplates) ? db.settings.noteTemplates : [];
  noteChips.innerHTML = list.map((t, idx) =>
    `<button class="note-chip" type="button" data-idx="${idx}" onclick="applyNoteChip(this.dataset.idx)">+ ${esc(t)}</button>`
  ).join("");
}
function applyNoteChip(idx) {
  const list = Array.isArray(db.settings.noteTemplates) ? db.settings.noteTemplates : [];
  const txt = list[Number(idx)]; if (!txt) return;
  const cur = dlNote.value.trim();
  if (!cur) dlNote.value = txt;
  else if (!cur.toLowerCase().includes(txt.toLowerCase())) dlNote.value = `${cur}. ${txt}`;
  saveDraft();
}

function renderSupSigPreviews() {
  const s = db.settings.supplierSignature || "";
  const h = s ? `<img src="${s}" alt="Můj podpis"/>` : `<span style="color:#64748b;">Podpis zatím není uložen</span>`;
  editorSupSigBox.innerHTML = h; settingsSupSigBox.innerHTML = h;
}

function renderCustSigPreview() {
  const s = (currentNote && currentNote.signature) ? currentNote.signature : "";
  editorCustSigBox.innerHTML = s
    ? `<img src="${s}" alt="Podpis odběratele"/>`
    : `<span style="font-size:13px;color:#64748b;text-align:center;">Zákazník se zatím nepodepsal<br/><strong>Klepněte pro otevření velkého podpisu</strong></span>`;
}

function renderLogoPreview() {
  const l = db.settings.companyLogo || "";
  settingsLogoBox.innerHTML = l
    ? `<img src="${l}" alt="Logo firmy" style="max-height:46px;max-width:160px;object-fit:contain;"/>`
    : `<span style="color:#64748b;">Logo zatím není nastaveno</span>`;
}

function onLogoFileSelected(input) {
  const file = input.files && input.files[0]; if (!file) return;
  const reader = new FileReader();
  reader.onload = e => {
    const img = new Image();
    img.onload = () => {
      const scale = Math.min(1, 420 / img.width, 160 / img.height);
      const w = Math.max(1, Math.round(img.width * scale)), h = Math.max(1, Math.round(img.height * scale));
      const c = document.createElement("canvas"); c.width = w; c.height = h;
      c.getContext("2d").drawImage(img, 0, 0, w, h);
      db.settings.companyLogo = c.toDataURL("image/png");
      persist(true); renderLogoPreview(); alert("Logo firmy bylo uloženo.");
    };
    img.src = e.target.result;
  };
  reader.readAsDataURL(file); input.value = "";
}

function removeCompanyLogo() {
  if (!db.settings.companyLogo) return;
  db.settings.companyLogo = ""; persist(true); renderLogoPreview();
}

function renderNoteItems() {
  if (!currentNote.items.length) {
    dlItemsContainer.innerHTML = `<div style="text-align:center;padding:14px;color:#64748b;font-size:13px;">Zatím žádné položky. Přidejte materiál výše.</div>`;
    dlSummaryLabel.textContent = "Počet položek: 0"; dlTotalText.textContent = ""; return;
  }
  let baseTotal = 0, anyPriced = false;
  const len = currentNote.items.length;
  dlItemsContainer.innerHTML = currentNote.items.map((it, idx) => {
    const p = hasPrice(it.price), line = p ? round2((Number(it.qty)||0)*Number(it.price)) : 0;
    const step = it.unit === "hod" ? 0.5 : 1;
    if (p) { baseTotal = round2(baseTotal+line); anyPriced = true; }
    return `<div class="item-row">
      <div class="item-top"><div class="item-name">${idx+1}. ${esc(it.name)}</div>
        <div style="display:flex;gap:4px;flex-shrink:0;">
          <button class="btn btn-outline btn-xs" type="button" onclick="moveNoteItem(${idx},-1)" ${idx===0?"disabled style='opacity:.35;'":""}>↑</button>
          <button class="btn btn-outline btn-xs" type="button" onclick="moveNoteItem(${idx},1)" ${idx===len-1?"disabled style='opacity:.35;'":""}>↓</button>
          <button class="btn btn-outline btn-xs" type="button" onclick="openEditNoteItem(${idx})">✏️</button>
          <button class="btn btn-danger btn-xs" type="button" onclick="removeNoteItem(${idx})">✕</button>
        </div></div>
      <div class="item-controls">
        <div class="qty-box">
          <button type="button" onclick="changeQty(${idx},-${step})">−</button>
          <input class="qty-input" type="number" step="any" min="0" value="${it.qty}" onchange="changeQtyDirect(${idx},this.value)"/>
          <span class="qty-unit">${esc(it.unit)}</span>
          <button type="button" onclick="changeQty(${idx},${step})">+</button>
        </div>
        <div class="price-opt-wrap">
          <input class="price-opt-input" type="number" step="0.01" min="0" inputmode="decimal" placeholder="Cena/j. (volit.)" value="${p?it.price:""}" onchange="changeItemPrice(${idx},this.value)"/>
          <span>Kč</span>
        </div>
        <div style="font-weight:800;">${p?fmtKc(line):""}</div>
      </div></div>`;
  }).join("");
  dlSummaryLabel.textContent = `Položek: ${currentNote.items.length}`;
  dlTotalText.textContent = anyPriced ? `Bez DPH: ${fmtKc(baseTotal)}` : "Ceny nevyplněny";
}

function moveNoteItem(idx, dir) {
  const target = idx + dir;
  if (target < 0 || target >= currentNote.items.length) return;
  const arr = currentNote.items, tmp = arr[idx]; arr[idx] = arr[target]; arr[target] = tmp;
  renderNoteItems(); saveDraft();
}
const changeQty = (i,d) => {
  const minVal = currentNote.items[i].unit === "hod" ? 0.5 : 0.1;
  currentNote.items[i].qty = Math.max(minVal, round2((Number(currentNote.items[i].qty)||0)+d));
  renderNoteItems(); saveDraft();
};
const changeQtyDirect = (i,v) => { const n = Number(String(v).replace(",",".")); if(!isNaN(n)&&n>=0) currentNote.items[i].qty = round2(n); renderNoteItems(); saveDraft(); };
const changeItemPrice = (i,v) => { const s = String(v).trim().replace(",","."); currentNote.items[i].price = s===""?"":Math.max(0,Number(s)||0); renderNoteItems(); saveDraft(); };
const removeNoteItem = i => { currentNote.items.splice(i,1); renderNoteItems(); saveDraft(); };

function openEditNoteItem(idx) {
  const it = currentNote.items[idx]; if(!it) return;
  editItemIdx.value = idx; editItemName.value = it.name || "";
  editItemQty.value = it.qty ?? 1; editItemUnit.value = it.unit || "ks";
  editItemPrice.value = hasPrice(it.price) ? it.price : "";
  openModal("modalEditNoteItem");
}
function appendSnToEditName() {
  const v = editItemName.value.trim();
  editItemName.value = v ? `${v} (S/N: )` : "S/N: ";
  editItemName.focus();
}
function submitEditNoteItem() {
  const idx = Number(editItemIdx.value), name = editItemName.value.trim();
  if (!name) { alert("Zadejte název položky."); return; }
  const pq = Number(String(editItemQty.value).replace(",","."));
  const qty = (!isNaN(pq) && pq > 0) ? round2(pq) : 1;
  const unit = editItemUnit.value, rp = editItemPrice.value.trim().replace(",",".");
  const price = rp === "" ? "" : Math.max(0, Number(rp) || 0);
  currentNote.items[idx] = { name, qty, unit, price };
  renderNoteItems(); saveDraft(); closeModal("modalEditNoteItem");
}

function createSigPad(el, strokeW) {
  const ctx = el.getContext("2d"); let draw=false, has=false;
  function resize() {
    const r = el.getBoundingClientRect(), dpr = Math.max(window.devicePixelRatio||1,1);
    const h = el.clientHeight || r.height || 180;
    if (!r.width) return;
    const old = has ? el.toDataURL() : null;
    el.width = r.width*dpr; el.height = h*dpr; ctx.setTransform(dpr,0,0,dpr,0,0);
    ctx.lineWidth=strokeW||2.6; ctx.lineCap="round"; ctx.lineJoin="round"; ctx.strokeStyle="#000";
    if (old) load(old);
  }
  function clear() { ctx.clearRect(0,0,el.width,el.height); has=false; }
  function load(url) {
    clear(); if(!url) return;
    const img = new Image();
    img.onload = () => {
      const r=el.getBoundingClientRect(), cw = r.width || 300, ch = el.clientHeight || r.height || 180;
      const sc = Math.min(cw / img.width, ch / img.height);
      ctx.drawImage(img, (cw - img.width*sc)/2, (ch - img.height*sc)/2, img.width*sc, img.height*sc);
      has=true;
    };
    img.src = url;
  }
  const exportPng = () => has ? el.toDataURL("image/png") : "";
  const pos = e => { const r=el.getBoundingClientRect(); return {x:e.clientX-r.left, y:e.clientY-r.top}; };
  el.addEventListener("pointerdown", e => { e.preventDefault(); try { el.setPointerCapture(e.pointerId); } catch(_){} draw=true; has=true; const p=pos(e); ctx.beginPath(); ctx.moveTo(p.x,p.y); });
  el.addEventListener("pointermove", e => { if(!draw) return; e.preventDefault(); const p=pos(e); ctx.lineTo(p.x,p.y); ctx.stroke(); });
  const stop = () => { draw=false; };
  el.addEventListener("pointerup", stop); el.addEventListener("pointercancel", stop); window.addEventListener("pointerup", stop);
  return {resize, clear, load, exportPng};
}

const custSigPad = createSigPad(custSigCanvas, 3.0);
const supSigPad = createSigPad(supSigCanvas, 2.6);
function openCustSigModal() { openModal("modalCustSig"); setTimeout(()=>{ custSigPad.resize(); custSigPad.load(currentNote.signature||""); }, 40); }
const clearCustModalSignature = () => custSigPad.clear();
function saveCustSignature() { currentNote.signature = custSigPad.exportPng(); renderCustSigPreview(); saveDraft(); closeModal("modalCustSig"); }
function clearSignature() { currentNote.signature = ""; custSigPad.clear(); renderCustSigPreview(); saveDraft(); }
function openSupSigModal() { openModal("modalSupSig"); setTimeout(()=>{ supSigPad.resize(); supSigPad.load(db.settings.supplierSignature||""); },40); }
const clearSupSignature = () => supSigPad.clear();
function saveSupSignature() { db.settings.supplierSignature=supSigPad.exportPng(); persist(true); renderSupSigPreviews(); closeModal("modalSupSig"); alert("Váš podpis byl uložen."); }

function fetchAres() {
  const rawIco = custIco.value.trim().replace(/\s+/g, "");
  if(!rawIco){ alert("Zadejte IČO."); return; }
  if (window.AndroidApp && AndroidApp.lookupAres) { AndroidApp.lookupAres(rawIco); return; }
  const cleaned = rawIco.padStart(8, "0");
  if (!/^\d{8}$/.test(cleaned)) { alert("IČO musí mít 8 číslic."); return; }
  fetch(`https://ares.gov.cz/ekonomicke-subjekty-v-be/rest/ekonomicke-subjekty/${cleaned}`, { headers:{ "Accept":"application/json" } })
  .then(r => { if (!r.ok) throw new Error("Subjekt nenalezen v ARES (kód " + r.status + ")."); return r.json(); })
  .then(json => {
    custIco.value = cleaned; custName.value = json.obchodniJmeno || "";
    custAddress.value = (json.sidlo && json.sidlo.textovaAdresa) ? json.sidlo.textovaAdresa : "";
    custDic.value = json.dic || ""; saveDraft();
  })
  .catch(err => alert(err.message || "Nepodařilo se připojit k ARES."));
}
window.onAresResult = str => {
  try {
    const r = JSON.parse(str); if(!r.ok){ alert(r.error||"Chyba ARES."); return; }
    custIco.value=r.ico||""; custName.value=r.name||""; custAddress.value=r.address||""; custDic.value=r.dic||""; saveDraft();
  } catch(_){ alert("Chyba odpovědi ARES."); }
};

function findCustomerByPco() {
  const pco = dlPco.value.trim().toLowerCase();
  if (!pco) { openCustomerPicker(); return; }
  const exact = db.customers.find(c => (c.pco||"").trim().toLowerCase() === pco);
  if (exact) { applyCustomer(exact); alert(`Zákazník nalezen: ${exact.name}`); return; }
  const matches = db.customers.filter(c => (c.pco||"").toLowerCase().includes(pco));
  if (matches.length === 1) { applyCustomer(matches[0]); alert(`Zákazník nalezen: ${matches[0].name}`); }
  else if (matches.length > 1) { custSearch.value = dlPco.value.trim(); renderCustomersPicker(); openModal("modalCustomers"); }
  else alert("Zákazník s tímto číslem PCO zatím není uložený. Vyplňte odběratele níže a klikněte na „Uložit odběratele“.");
}
function applyCustomer(c) {
  if (c.pco) dlPco.value = c.pco;
  custIco.value = c.ico || ""; custName.value = c.name || "";
  custAddress.value = c.address || ""; custDic.value = c.dic || "";
  custEmail.value = c.email || ""; saveDraft();
}
function saveCurrentCustomer() {
  const name = custName.value.trim(); if(!name){ alert("Zadejte název odběratele."); return; }
  const pco = dlPco.value.trim();
  const c = { id:"c_"+Date.now(), pco, ico:custIco.value.trim(), name, address:custAddress.value.trim(), dic:custDic.value.trim(), email:custEmail.value.trim() };
  const idx = db.customers.findIndex(x => (pco && (x.pco||"").toLowerCase()===pco.toLowerCase()) || (c.ico && x.ico===c.ico) || x.name.toLowerCase()===c.name.toLowerCase());
  if (idx>=0) db.customers[idx]={...db.customers[idx],...c}; else db.customers.unshift(c);
  persist(true); alert(pco ? `Odběratel uložen pod PCO ${pco}.` : "Odběratel uložen.");
}
function openCustomerPicker() { custSearch.value = ""; renderCustomersPicker(); openModal("modalCustomers"); }
function renderCustomersPicker() {
  const q = (custSearch.value||"").trim().toLowerCase();
  const list = db.customers.filter(c => (c.pco||"").toLowerCase().includes(q) || (c.name||"").toLowerCase().includes(q) || (c.ico||"").toLowerCase().includes(q) || (c.email||"").toLowerCase().includes(q));
  customersList.innerHTML = list.length ? list.map(c=>`
    <div class="list-card"><div class="list-card-main" data-id="${esc(c.id)}" onclick="pickCustomerById(this.dataset.id)" style="cursor:pointer;">
      <div class="list-card-title">${c.pco ? `[PCO ${esc(c.pco)}] ` : ""}${esc(c.name)}</div>
      <div class="list-card-sub">${esc(c.address)}${c.ico?" • IČO: "+esc(c.ico):""}${c.email?" • "+esc(c.email):""}</div></div>
      <button class="btn btn-danger btn-sm" data-id="${esc(c.id)}" onclick="deleteCustomerById(this.dataset.id)">Smazat</button></div>`).join("") : `<p style="color:#64748b;">Žádní uložení odběratelé nenalezeni.</p>`;
}
function pickCustomerById(id) { const c=db.customers.find(x=>x.id===id); if(c) applyCustomer(c); closeModal("modalCustomers"); }
function deleteCustomerById(id) { db.customers=db.customers.filter(x=>x.id!==id); persist(true); renderCustomersPicker(); }

function getSortedMaterials(q) {
  const ql = (q||"").toLowerCase();
  return db.materials.filter(m => m.name.toLowerCase().includes(ql) || (m.code||"").toLowerCase().includes(ql)).slice().sort((a,b) => (b.fav ? 1 : 0) - (a.fav ? 1 : 0));
}
function toggleMaterialFav(id) { const m = db.materials.find(x => x.id === id); if (!m) return; m.fav = !m.fav; persist(true); renderMaterials(); }
function renderMaterials() {
  const list = getSortedMaterials(matSearch.value);
  materialsList.innerHTML = list.length ? list.map(m=>`
    <div class="list-card ${m.fav ? "fav-card" : ""}"><div class="list-card-main">
      <div class="list-card-title">${m.fav ? "★ " : ""}${esc(m.name)}</div>
      <div class="list-card-sub">Jednotka: ${esc(m.unit)}${hasPrice(m.price)?" • "+fmtKc(m.price):""} ${m.code?"• "+esc(m.code):""}</div></div>
      <div class="list-card-actions">
        <button class="btn btn-sm ${m.fav ? "btn-orange" : "btn-outline"}" data-id="${esc(m.id)}" onclick="toggleMaterialFav(this.dataset.id)" title="Oblíbené">${m.fav ? "★" : "☆"}</button>
        <button class="btn btn-outline btn-sm" data-id="${esc(m.id)}" onclick="openMaterialForm(this.dataset.id)">Upravit</button>
        <button class="btn btn-danger btn-sm" data-id="${esc(m.id)}" onclick="deleteMaterial(this.dataset.id)">✕</button>
      </div></div>`).join("") : `<p style="color:#64748b;">Žádný materiál nenalezen.</p>`;
}
function openMaterialForm(id) {
  const m = id ? db.materials.find(x=>x.id===id) : null;
  matFormTitle.textContent = m ? "Upravit materiál" : "Přidat materiál";
  matFormId.value=m?m.id:""; matFormName.value=m?m.name:""; matFormUnit.value=m?m.unit:"ks";
  matFormPrice.value=(m&&hasPrice(m.price))?m.price:""; matFormCode.value=m?(m.code||""):"";
  openModal("modalMatForm");
}
function submitMaterialForm() {
  const id=matFormId.value, name=matFormName.value.trim(), unit=matFormUnit.value, rp=matFormPrice.value.trim(), code=matFormCode.value.trim();
  const price = rp===""?"":Math.max(0,Number(rp)||0);
  if(!name){ alert("Zadejte název."); return; }
  if(id){ const i=db.materials.findIndex(x=>x.id===id); if(i>=0) db.materials[i]={...db.materials[i], id, name, unit, price, code}; }
  else db.materials.unshift({id:"m_"+Date.now(),name,unit,price,code,fav:false});
  persist(true); closeModal("modalMatForm"); renderMaterials();
}
function deleteMaterial(id) { if(!confirm("Opravdu smazat?")) return; db.materials=db.materials.filter(x=>x.id!==id); persist(true); renderMaterials(); }
function openMaterialPicker() { pickerSearch.value=""; renderPickerMaterials(); openModal("modalPicker"); }
function renderPickerMaterials() {
  const list = getSortedMaterials(pickerSearch.value);
  pickerList.innerHTML = list.map(m=>`
    <div class="list-card ${m.fav ? "fav-card" : ""}" style="cursor:pointer;" data-id="${esc(m.id)}" onclick="pickMaterial(this.dataset.id)">
      <div class="list-card-main"><div class="list-card-title">${m.fav ? "★ " : ""}${esc(m.name)}</div>
        <div class="list-card-sub">Jednotka: ${esc(m.unit)}${hasPrice(m.price)?" • "+fmtKc(m.price):""}</div></div>
      <span class="btn btn-orange btn-sm">+ Přidat</span></div>`).join("") || `<p style="color:#64748b;">Nic nenalezeno.</p>`;
}
function pickMaterial(id) {
  const m = db.materials.find(x=>x.id===id); if(!m) return;
  currentNote.items.push({name:m.name,qty:1,unit:m.unit,price:hasPrice(m.price)?m.price:""});
  renderNoteItems(); saveDraft(); closeModal("modalPicker");
}
function openCustomItemModal() { customName.value=""; customQty.value="1"; customUnit.value="ks"; customPrice.value=""; customSaveToCatalog.checked=true; openModal("modalCustomItem"); }
function submitCustomItem() {
  const name=customName.value.trim(), parsedQty = Number(String(customQty.value).replace(",","."));
  const qty = (!isNaN(parsedQty) && parsedQty > 0) ? round2(parsedQty) : 1;
  const unit=customUnit.value, rp=customPrice.value.trim();
  const price = rp===""?"":Math.max(0,Number(String(rp).replace(",","."))||0);
  if(!name){ alert("Zadejte název."); return; }
  currentNote.items.push({name,qty,unit,price});
  let addedCat = false;
  if(customSaveToCatalog.checked && !db.materials.some(m=>m.name.toLowerCase()===name.toLowerCase())) {
    db.materials.unshift({id:"m_"+Date.now(),name,unit,price:"",code:"",fav:false}); addedCat = true;
  }
  persist(addedCat); renderNoteItems(); saveDraft(); closeModal("modalCustomItem");
}

function saveCurrentDeliveryNote(toast) {
  syncEditorToNote();
  const idx = db.notes.findIndex(n=>n.id===currentNote.id);
  const copy = JSON.parse(JSON.stringify(currentNote));
  if (idx>=0) db.notes[idx]=copy; else db.notes.unshift(copy);
  persistLocalOnly(); cloudSaveNote(copy); saveDraft();
  if(toast) alert("Dodací list uložen.");
}

function formatMonthLabel(ym) {
  if (!ym || !/^\d{4}-\d{2}$/.test(ym)) return "Bez data";
  const [y, m] = ym.split("-"); return `${MONTH_NAMES[Number(m)-1] || m} ${y}`;
}
function populateHistoryMonths() {
  const sel = document.getElementById("histMonthFilter"), prev = sel.value || "RECENT_AND_MONTHS";
  const monthsSet = new Set(), curYm = todayISO().slice(0, 7);
  monthsSet.add(curYm);
  db.notes.forEach(n => { if (n.date && /^\d{4}-\d{2}/.test(n.date)) monthsSet.add(n.date.slice(0, 7)); });
  const sorted = Array.from(monthsSet).sort().reverse();
  sel.innerHTML = `<option value="RECENT_AND_MONTHS">Posledních 30 dní + měsíce</option><option value="LAST30">Jen posledních 30 dní</option><option value="ALL">Všechny dodáky (v kuse)</option>` +
    sorted.map(ym => `<option value="${ym}">${formatMonthLabel(ym)}${ym === curYm ? " (tento měsíc)" : ""}</option>`).join("");
  sel.value = ["RECENT_AND_MONTHS", "LAST30", "ALL", ...sorted].includes(prev) ? prev : "RECENT_AND_MONTHS";
}
function calcNotesTotals(arr) {
  let hod = 0, km = 0;
  arr.forEach(n => (n.items || []).forEach(it => { const val = Number(it.qty) || 0; if (it.unit === "hod") hod = round2(hod + val); else if (it.unit === "km") km = round2(km + val); }));
  return { hod, km };
}
function sortNotesNewest(arr) {
  return arr.slice().sort((a, b) => ((b.date||"") !== (a.date||"")) ? (b.date||"").localeCompare(a.date||"") : String(b.id||"").localeCompare(String(a.id||"")));
}
function renderHistCardHtml(n) {
  const pco = n.pco || n.orderNum || "";
  const title = pco ? `PCO ${esc(pco)} — ${esc(n.customer?.name||"Bez odběratele")}` : esc(n.customer?.name||"Bez odběratele");
  return `<div class="hist-card"><div class="hist-card-top"><div class="list-card-main">
    <div class="list-card-title">${title}</div><div class="list-card-sub">${formatDateCz(n.date)} • ${(n.items||[]).length} položek</div></div>
    <button class="btn btn-danger btn-xs" data-id="${esc(n.id)}" onclick="deleteNoteFromHistory(this.dataset.id)">✕</button></div>
    <div class="hist-card-actions">
      <button class="btn btn-outline btn-sm" data-id="${esc(n.id)}" onclick="loadNoteFromHistory(this.dataset.id)">Otevřít</button>
      <button class="btn btn-outline btn-sm" data-id="${esc(n.id)}" onclick="duplicateNoteFromHistory(this.dataset.id)">📋 Kopie</button>
      <button class="btn btn-orange btn-sm" data-id="${esc(n.id)}" onclick="shareNotePdfById(this.dataset.id)">📤 PDF</button>
      <button class="btn btn-outline btn-sm" style="border-color:#16a34a;color:#15803d;" data-id="${esc(n.id)}" onclick="shareNoteExcelById(this.dataset.id)">📊 Excel</button>
    </div></div>`;
}
function toggleHistMonth(ym) { if (expandedHistMonths.has(ym)) expandedHistMonths.delete(ym); else expandedHistMonths.add(ym); renderHistory(); }

function renderHistory() {
  const mode = document.getElementById("histMonthFilter").value || "RECENT_AND_MONTHS";
  const q = (histSearch.value||"").trim().toLowerCase(), cutoff30 = getCutoff30ISO();
  const matchesSearch = n => !q || (n.pco||n.orderNum||"").toLowerCase().includes(q) || (n.customer?.name||"").toLowerCase().includes(q) || formatDateCz(n.date).toLowerCase().includes(q);

  if (mode === "RECENT_AND_MONTHS") {
    const searched = sortNotesNewest(db.notes.filter(matchesSearch));
    const recent = searched.filter(n => !n.date || n.date >= cutoff30), older = searched.filter(n => n.date && n.date < cutoff30);
    const recTot = calcNotesTotals(recent);
    histSummary.innerHTML = `<span>Posledních 30 dní: <strong>${recent.length}</strong></span><span>Práce: <strong>${fmtNum(recTot.hod)} hod</strong></span><span>Cesta: <strong>${fmtNum(recTot.km)} km</strong></span>`;
    let html = `<div class="hist-sec-title"><span>Posledních 30 dní</span><span>${recent.length} listů</span></div>`;
    html += recent.length ? recent.map(renderHistCardHtml).join("") : `<p style="color:#64748b;font-size:13px;margin:4px 0 12px;">Za posledních 30 dní nejsou žádné dodací listy.</p>`;
    if (older.length) {
      const groups = new Map();
      older.forEach(n => { const ym = (n.date && /^\d{4}-\d{2}/.test(n.date)) ? n.date.slice(0, 7) : "0000-00"; if (!groups.has(ym)) groups.set(ym, []); groups.get(ym).push(n); });
      const yms = Array.from(groups.keys()).sort().reverse();
      html += `<div class="hist-sec-title"><span>Starší podle měsíců</span><span>${older.length} listů</span></div>`;
      html += yms.map(ym => {
        const arr = groups.get(ym), tot = calcNotesTotals(arr), isOpen = q !== "" || expandedHistMonths.has(ym), label = ym === "0000-00" ? "Bez data" : formatMonthLabel(ym);
        return `<div class="hist-month-group"><button type="button" class="hist-month-hdr ${isOpen ? "open" : ""}" data-ym="${esc(ym)}" onclick="toggleHistMonth(this.dataset.ym)">
          <strong>${isOpen ? "▼" : "▶"} ${esc(label)}</strong><span style="font-size:12px;color:#475569;"><strong>${arr.length}</strong> • ${fmtNum(tot.hod)} hod • ${fmtNum(tot.km)} km</span></button>
          ${isOpen ? `<div class="hist-month-body">${arr.map(renderHistCardHtml).join("")}</div>` : ""}</div>`;
      }).join("");
    }
    historyList.innerHTML = html;
    return;
  }
  const list = sortNotesNewest(db.notes.filter(n => matchesSearch(n) && (mode === "LAST30" ? (!n.date || n.date >= cutoff30) : (mode === "ALL" || (n.date || "").startsWith(mode)))));
  const tot = calcNotesTotals(list);
  histSummary.innerHTML = `<span>Dodáků: <strong>${list.length}</strong></span><span>Práce: <strong>${fmtNum(tot.hod)} hod</strong></span><span>Cesta: <strong>${fmtNum(tot.km)} km</strong></span>`;
  historyList.innerHTML = list.length ? list.map(renderHistCardHtml).join("") : `<p style="color:#64748b;">Žádné dodací listy pro vybraný filtr.</p>`;
}

function shareNotePdfById(id) {
  const f = db.notes.find(n => n.id === id); if (!f) return;
  if (window.AndroidApp && AndroidApp.sharePdf) AndroidApp.sharePdf(JSON.stringify({ note: f, settings: db.settings }));
  else openPreviewForNote(f);
}
function shareNoteExcelById(id) {
  const f = db.notes.find(n => n.id === id); if (!f) return;
  if (window.AndroidApp && AndroidApp.shareExcel) AndroidApp.shareExcel(JSON.stringify({ note: f, settings: db.settings }));
  else downloadExcelWeb(f, db.settings);
}
function loadNoteFromHistory(id) {
  const f = db.notes.find(n=>n.id===id); if(!f) return;
  syncEditorToNote();
  const isUnsavedDraft = currentNote.items.length > 0 && !db.notes.some(x => x.id === currentNote.id);
  if (isUnsavedDraft && !confirm("V editoru máš neuložený dodací list. Otevřením staršího listu ho přepíšeš. Pokračovat?")) return;
  currentNote = JSON.parse(JSON.stringify(f)); fillEditorFromNote(); saveDraft();
  switchTab("editor", document.querySelector('[data-tab="editor"]'));
}
function duplicateNoteFromHistory(id) {
  const f = db.notes.find(n=>n.id===id); if(!f) return;
  syncEditorToNote();
  if (currentNote.items.length > 0 && !confirm("Vytvořit kopii z historie? Aktuálně rozepsané položky v editoru budou nahrazeny.")) return;
  const c = JSON.parse(JSON.stringify(f));
  c.id = "dl_" + Date.now(); c.date = todayISO(); c.handoverDate = todayISO(); c.signature = ""; c.prevzal = "";
  if (!c.expedoval) c.expedoval = db.settings.defaultExpedoval || "";
  currentNote = c; fillEditorFromNote(); saveDraft();
  switchTab("editor", document.querySelector('[data-tab="editor"]'));
}
function deleteNoteFromHistory(id) {
  if(!confirm("Smazat tento dodací list?")) return;
  db.notes=db.notes.filter(n=>n.id!==id); persistLocalOnly(); cloudDeleteNote(id); populateHistoryMonths(); renderHistory();
}

function renderSettings() {
  const s = db.settings;
  setCompanyName.value=s.companyName||""; setCompanyAddress.value=s.companyAddress||"";
  setCompanyIco.value=s.companyIco||""; setCompanyDic.value=s.companyDic||"";
  setShowDic.checked=!!s.showDic; setCompanyContact.value=s.companyContact||"";
  setDefaultExpedoval.value=s.defaultExpedoval||"";
  setNoteTemplates.value=(Array.isArray(s.noteTemplates)?s.noteTemplates:[]).join("\n");
  renderSupSigPreviews(); renderLogoPreview();
  if (isAndroid) renderAutoBackupStatus();
}
function saveSettings() {
  const tpl = setNoteTemplates.value.split("\n").map(x=>x.trim()).filter(Boolean);
  db.settings = {...db.settings, companyName:setCompanyName.value.trim(), companyAddress:setCompanyAddress.value.trim(),
    companyIco:setCompanyIco.value.trim(), companyDic:setCompanyDic.value.trim(), showDic:setShowDic.checked,
    companyContact:setCompanyContact.value.trim(), defaultExpedoval:setDefaultExpedoval.value.trim(), noteTemplates:tpl};
  persist(true); renderNoteChips(); alert("Nastavení firmy uloženo.");
}

function renderAutoBackupStatus(rawJson) {
  if (!window.AndroidApp || !AndroidApp.getAutoBackupStatus) return;
  try {
    const st = JSON.parse(rawJson || AndroidApp.getAutoBackupStatus());
    autoBackupEnabled.checked = st.enabled !== false;
    autoBackupTime.value = `${String(st.hour ?? 2).padStart(2, "0")}:${String(st.minute ?? 0).padStart(2, "0")}`;
    const folderTxt = st.hasFolder ? esc(st.folderName || "Vybraná složka") : "Zatím nevybrána";
    const lastTxt = st.lastTimeText ? `${esc(st.lastTimeText)} (${esc(st.lastStatus)})` : esc(st.lastStatus || "—");
    autoBackupInfo.innerHTML = `Složka: <strong>${folderTxt}</strong><br/>Poslední záloha: <strong>${lastTxt}</strong>`;
  } catch(_) {}
}
window.onAutoBackupUpdated = jsonStr => renderAutoBackupStatus(jsonStr);
const chooseAutoBackupFolder = () => { persistLocalOnly(); if (window.AndroidApp && AndroidApp.chooseAutoBackupFolder) AndroidApp.chooseAutoBackupFolder(); };
function saveAutoBackupPrefs() {
  if (!window.AndroidApp || !AndroidApp.setAutoBackupSettings) return;
  const parts = (autoBackupTime.value || "02:00").split(":"), ph = Number(parts[0]), pm = Number(parts[1]);
  AndroidApp.setAutoBackupSettings(autoBackupEnabled.checked, Math.min(23, Math.max(0, isNaN(ph) ? 2 : ph)), Math.min(59, Math.max(0, isNaN(pm) ? 0 : pm)));
}
const runAutoBackupNow = () => { persistLocalOnly(); if (window.AndroidApp && AndroidApp.runAutoBackupNow) AndroidApp.runAutoBackupNow(); };

function saveBackupFile() {
  const j = JSON.stringify(db, null, 2);
  if (window.AndroidApp && AndroidApp.saveBackupToFile) AndroidApp.saveBackupToFile(j);
  else { const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([j], {type:"application/json"})); a.download = `zaloha_dodaci_listy_${todayISO()}.json`; a.click(); }
}
function shareBackupFile() {
  const j = JSON.stringify(db, null, 2);
  if (window.AndroidApp && AndroidApp.shareBackupFile) AndroidApp.shareBackupFile(j);
  else if (window.AndroidApp && AndroidApp.shareText) AndroidApp.shareText("Záloha Dodací listy SAFEGUARD", j);
  else saveBackupFile();
}
const triggerImportBackupFile = () => { if (window.AndroidApp && AndroidApp.importBackupFromFile) AndroidApp.importBackupFromFile(); else document.getElementById("backupFileInput").click(); };
function onWebBackupFileSelected(input) {
  const f = input.files && input.files[0]; if (!f) return;
  const r = new FileReader(); r.onload = e => applyImportedBackupText(e.target.result); r.readAsText(f); input.value = "";
}
window.onBackupFileLoaded = raw => applyImportedBackupText(raw);
async function applyImportedBackupText(raw) {
  if (!raw || !String(raw).trim()) { alert("Soubor je prázdný."); return; }
  try {
    const p = JSON.parse(raw); if (!p.materials || !p.settings) throw 0;
    db = {...defaultData(), ...p, settings:{...defaultData().settings, ...(p.settings||{})}};
    persist(true);
    if (fsDb && fbUser) { for (const n of db.notes) { if (n && n.id) cloudSaveNote(n); } }
    renderSettings(); renderMaterials(); populateHistoryMonths(); renderHistory(); newDeliveryNote(); saveDraft();
    alert("Záloha byla úspěšně obnovena.");
  } catch(_) { alert("Vybraný soubor není platná záloha aplikace."); }
}

function openPreview() { saveCurrentDeliveryNote(false); openPreviewForNote(currentNote); }
function openPreviewForNote(noteObj) {
  previewNoteRef = noteObj;
  const s=db.settings, n=noteObj, rows=[], totalRows=Math.max(12,(n.items||[]).length);
  let baseTotal=0, anyPriced=false;
  for (let i=0; i<totalRows; i++) {
    const it = (n.items||[])[i];
    if (it) {
      const p = hasPrice(it.price), line = p ? round2((Number(it.qty)||0)*Number(it.price)) : 0;
      if (p) { baseTotal = round2(baseTotal + line); anyPriced = true; }
      rows.push(`<tr><td class="dl-c">${i+1}</td><td>${esc(it.name)}</td><td class="dl-c">${fmtNum(it.qty)}</td><td class="dl-c">${esc(it.unit)}</td><td class="dl-r">${p?fmtKc(it.price):""}</td><td class="dl-r">${p?fmtKc(line):""}</td></tr>`);
    } else rows.push(`<tr><td>&nbsp;</td><td></td><td></td><td></td><td></td><td></td></tr>`);
  }
  const cust = n.customer || {}, dicSup = s.showDic&&s.companyDic ? `<br/>DIČ: ${esc(s.companyDic)}` : "", dicCust = cust.dic ? `<br/>DIČ: ${esc(cust.dic)}` : "";
  const custEmailHtml = cust.email ? `<div style="font-size:10.5px;margin-top:2px;">${esc(cust.email)}</div>` : "";
  const supSig = (n.includeSupplierSig!==false && s.supplierSignature) ? s.supplierSignature : "", pcoVal = n.pco || n.orderNum || "";
  const logoHtml = s.companyLogo ? `<img class="dl-logo-img" src="${s.companyLogo}" alt="Logo"/>` : "";

  printArea.innerHTML = `
    <div class="dl-top"><div class="dl-top-left">${logoHtml}<span class="dl-title">DODACÍ LIST</span></div></div>
    <div class="dl-parties">
      <div class="dl-party"><div><div class="dl-party-lbl">Dodavatel:</div><div class="dl-party-name">${esc(s.companyName)}</div><div>${esc(s.companyAddress)}</div><div style="font-size:10.5px;margin-top:2px;">${esc(s.companyContact)}</div></div><div class="dl-party-ids">IČ: <strong>${esc(s.companyIco)}</strong>${dicSup}</div></div>
      <div class="dl-party"><div><div class="dl-party-lbl">Odběratel:</div><div class="dl-party-name">${esc(cust.name||"—")}</div><div>${esc(cust.address)}</div>${custEmailHtml}</div><div class="dl-party-ids">${cust.ico?`IČ: <strong>${esc(cust.ico)}</strong>`:"IČ:"}${dicCust}</div></div>
    </div>
    <div class="dl-meta-row"><div>Datum vystavení: <strong>${formatDateCz(n.date)}</strong></div><div>Číslo PCO: <strong>${esc(pcoVal)}</strong></div></div>
    <div class="dl-main-box">
      <table class="dl-table"><thead><tr><th style="width:6%">Pol.</th><th style="width:43%">Druh dodávky</th><th style="width:10%">Počet</th><th style="width:8%">Jedn.</th><th style="width:16%">Cena za j.<br/>bez DPH</th><th style="width:17%">Cena celkem<br/>bez DPH</th></tr></thead><tbody>${rows.join("")}</tbody></table>
      <div class="dl-sum-row"><div class="dl-sum-lbl">CELKEM BEZ DPH</div><div class="dl-sum-val">${anyPriced ? fmtKc(baseTotal) : ""}</div></div>
      <div class="dl-bottom">
        <div class="dl-bottom-left"><div class="dl-note-box"><strong>Poznámka:</strong> ${esc(n.note || "")}</div>
          <div class="dl-handover"><div>SPZ: <strong>${esc(n.spz)}</strong></div><div>Převzal: <strong>${esc(n.prevzal)}</strong></div><div>Expedoval: <strong>${esc(n.expedoval)}</strong></div><div>Datum předání: <strong>${formatDateCz(n.handoverDate)}</strong></div></div></div>
        <div class="dl-bottom-right"><div class="dl-sigs-grid">
          <div class="dl-sig-cell"><div>Podpis dodavatele:</div>${supSig?`<img class="dl-sig-img" src="${supSig}"/>`:`<div style="height:52px"></div>`}</div>
          <div class="dl-sig-cell"><div>Podpis odběratele:</div>${n.signature?`<img class="dl-sig-img" src="${n.signature}"/>`:`<div style="height:52px"></div>`}</div>
        </div></div>
      </div>
    </div>`;
  previewOverlay.classList.add("open");
}
const closePreview = () => previewOverlay.classList.remove("open");

function buildNoteBaseName(n) {
  const p = (n.pco || n.orderNum || "").trim(), c = (n.customer?.name || "").trim(), d = (n.date || todayISO()).trim();
  const raw = (p && c) ? `DL_PCO_${p}_${c.slice(0,22)}` : (p ? `DL_PCO_${p}` : (c ? `DL_${c.slice(0,25)}` : `DL_${d}`));
  return raw.normalize("NFD").replace(/[\u0300-\u036f]/g,"").replace(/[\/\\]/g,"-").replace(/[^a-zA-Z0-9._-]/g,"_").replace(/_+/g,"_").replace(/^[_.-]+|[_.-]+$/g,"") || "Dodaci_list";
}
const triggerPrint = () => { const j = buildNoteBaseName(previewNoteRef || currentNote); if(window.AndroidApp&&AndroidApp.printDocument) AndroidApp.printDocument(j); else window.print(); };
function sharePreviewPdf() { const n = previewNoteRef || currentNote; if (window.AndroidApp && AndroidApp.sharePdf) AndroidApp.sharePdf(JSON.stringify({ note: n, settings: db.settings })); else window.print(); }
function sharePreviewExcel() { const n = previewNoteRef || currentNote; if (window.AndroidApp && AndroidApp.shareExcel) AndroidApp.shareExcel(JSON.stringify({ note: n, settings: db.settings })); else downloadExcelWeb(n, db.settings); }
function shareCurrentPdf() { saveCurrentDeliveryNote(false); if (window.AndroidApp && AndroidApp.sharePdf) AndroidApp.sharePdf(JSON.stringify({ note: currentNote, settings: db.settings })); else { openPreviewForNote(currentNote); setTimeout(() => window.print(), 250); } }
function shareCurrentExcel() { saveCurrentDeliveryNote(false); if (window.AndroidApp && AndroidApp.shareExcel) AndroidApp.shareExcel(JSON.stringify({ note: currentNote, settings: db.settings })); else downloadExcelWeb(currentNote, db.settings); }

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let i = 0; i < 256; i++) { let c = i; for (let k = 0; k < 8; k++) c = (c & 1) ? (0xEDB88320 ^ (c >>> 1)) : (c >>> 1); t[i] = c >>> 0; }
  return t;
})();
function crc32(bytes) { let c = 0xFFFFFFFF; for (let i = 0; i < bytes.length; i++) c = CRC_TABLE[(c ^ bytes[i]) & 0xFF] ^ (c >>> 8); return (c ^ 0xFFFFFFFF) >>> 0; }
function makeZipStore(files) {
  const enc = new TextEncoder(), localParts = [], centralParts = []; let offset = 0;
  const now = new Date();
  const dosTime = ((now.getHours() & 31) << 11) | ((now.getMinutes() & 63) << 5) | ((now.getSeconds() >> 1) & 31);
  const dosDate = (((Math.max(1980, now.getFullYear()) - 1980) & 127) << 9) | (((now.getMonth() + 1) & 15) << 5) | (now.getDate() & 31);
  for (const f of files) {
    const nameB = enc.encode(f.name), dataB = enc.encode(f.content), crc = crc32(dataB);
    const lh = new Uint8Array(30 + nameB.length), lv = new DataView(lh.buffer);
    lv.setUint32(0,0x04034b50,true); lv.setUint16(4,10,true); lv.setUint16(6,0,true); lv.setUint16(10,dosTime,true); lv.setUint16(12,dosDate,true); lv.setUint32(14,crc,true); lv.setUint32(18,dataB.length,true); lv.setUint32(22,dataB.length,true); lv.setUint16(26,nameB.length,true);
    lh.set(nameB, 30); localParts.push(lh, dataB);
    const ch = new Uint8Array(46 + nameB.length), cv = new DataView(ch.buffer);
    cv.setUint32(0,0x02014b50,true); cv.setUint16(4,20,true); cv.setUint16(6,10,true); cv.setUint16(8,0,true); cv.setUint16(12,dosTime,true); cv.setUint16(14,dosDate,true); cv.setUint32(16,crc,true); cv.setUint32(20,dataB.length,true); cv.setUint32(24,dataB.length,true); cv.setUint16(28,nameB.length,true); cv.setUint32(42,offset,true);
    ch.set(nameB, 46); centralParts.push(ch); offset += lh.length + dataB.length;
  }
  const cdSize = centralParts.reduce((s,p)=>s+p.length, 0), eocd = new Uint8Array(22), ev = new DataView(eocd.buffer);
  ev.setUint32(0,0x06054b50,true); ev.setUint16(8,files.length,true); ev.setUint16(10,files.length,true); ev.setUint32(12,cdSize,true); ev.setUint32(16,offset,true);
  const out = new Uint8Array(offset + cdSize + 22); let pos = 0;
  for (const p of localParts) { out.set(p, pos); pos += p.length; }
  for (const p of centralParts) { out.set(p, pos); pos += p.length; }
  out.set(eocd, pos); return out;
}
const xmlEsc = s => String(s||"").replace(/[\x00-\x08\x0B\x0C\x0E-\x1F]/g,"").replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;").replace(/"/g,"&quot;").replace(/'/g,"&apos;");

function downloadExcelWeb(note, settings) {
  const s = settings || {}, n = note || {}, dateStr = formatDateCz(n.date || ""), pcoStr = n.pco || n.orderNum || "";
  const supLines = [s.companyName || ""];
  if (s.companyAddress) supLines.push(s.companyAddress); if (s.companyContact) supLines.push(s.companyContact);
  supLines.push(`IČ: ${s.companyIco || ""}`); if (s.showDic && s.companyDic) supLines.push(`DIČ: ${s.companyDic}`);
  const cust = n.customer || {}, custLines = [cust.name || "—"];
  if (cust.address) custLines.push(cust.address); if (cust.email) custLines.push(cust.email);
  custLines.push(cust.ico ? `IČ: ${cust.ico}` : "IČ:"); if (cust.dic) custLines.push(`DIČ: ${cust.dic}`);

  const items = Array.isArray(n.items) ? n.items : [], totalRows = Math.max(12, items.length), merges = [];
  let rowsXml = "", sumTotal = 0;
  const strC = (r,st,v) => `<c r="${r}" s="${st}" t="inlineStr"><is><t xml:space="preserve">${xmlEsc(v)}</t></is></c>`;
  const empC = (r,st) => `<c r="${r}" s="${st}"/>`, numC = (r,st,v) => `<c r="${r}" s="${st}"><v>${v}</v></c>`;

  merges.push("A1:F1","A3:B3","C3:F3","A4:B4","C4:F4","A5:B5","C5:F5");
  rowsXml += `<row r="1" ht="26" customHeight="1">${strC("A1",1,"DODACÍ LIST")}${empC("B1",1)}${empC("C1",1)}${empC("D1",1)}${empC("E1",1)}${empC("F1",1)}</row><row r="2" ht="8" customHeight="1"/>`;
  rowsXml += `<row r="3" ht="20" customHeight="1">${strC("A3",8,"DODAVATEL:")}${empC("B3",8)}${strC("C3",8,"ODBĚRATEL:")}${empC("D3",8)}${empC("E3",8)}${empC("F3",8)}</row>`;
  rowsXml += `<row r="4" ht="78" customHeight="1">${strC("A4",10,supLines.join("\n"))}${empC("B4",10)}${strC("C4",10,custLines.join("\n"))}${empC("D4",10)}${empC("E4",10)}${empC("F4",10)}</row>`;
  rowsXml += `<row r="5" ht="20" customHeight="1">${strC("A5",4,"Datum vystavení: "+dateStr)}${empC("B5",4)}${strC("C5",4,"Číslo PCO: "+pcoStr)}${empC("D5",4)}${empC("E5",4)}${empC("F5",4)}</row><row r="6" ht="8" customHeight="1"/>`;
  rowsXml += `<row r="7" ht="28" customHeight="1">${strC("A7",3,"Pol.")}${strC("B7",3,"Druh dodávky")}${strC("C7",3,"Počet")}${strC("D7",3,"Jedn.")}${strC("E7",3,"Cena za j.\nbez DPH")}${strC("F7",3,"Cena celkem\nbez DPH")}</row>`;

  const firstItemRow = 8;
  for (let i = 0; i < totalRows; i++) {
    const r = firstItemRow + i, it = items[i], fml = `IF(OR(C${r}=&quot;&quot;,E${r}=&quot;&quot;),&quot;&quot;,ROUND(C${r}*E${r},2))`;
    rowsXml += `<row r="${r}" ht="20" customHeight="1">`;
    if (it) {
      const qty = Number(it.qty) || 0, qtyStr = Number.isInteger(qty) ? String(qty) : qty.toFixed(2), priced = hasPrice(it.price);
      rowsXml += numC(`A${r}`,5,String(i+1)) + strC(`B${r}`,4,it.name||"") + numC(`C${r}`,5,qtyStr) + strC(`D${r}`,5,it.unit||"") + (priced?numC(`E${r}`,6,Number(it.price).toFixed(2)):empC(`E${r}`,6));
      if (priced) {
        const lt = round2(qty * Number(it.price)); sumTotal = round2(sumTotal + lt);
        rowsXml += `<c r="F${r}" s="6"><f>${fml}</f><v>${lt.toFixed(2)}</v></c>`;
      } else rowsXml += `<c r="F${r}" s="6" t="str"><f>${fml}</f><v/></c>`;
    } else {
      rowsXml += empC(`A${r}`,5)+empC(`B${r}`,4)+empC(`C${r}`,5)+empC(`D${r}`,5)+empC(`E${r}`,6)+`<c r="F${r}" s="6" t="str"><f>${fml}</f><v/></c>`;
    }
    rowsXml += `</row>`;
  }

  const lastItemRow = firstItemRow + totalRows - 1, totalRow = lastItemRow + 1, noteRow = totalRow + 1, h1 = noteRow + 1, h2 = noteRow + 2, sigR = noteRow + 3;
  merges.push(`A${totalRow}:E${totalRow}`,`A${noteRow}:F${noteRow}`,`A${h1}:B${h1}`,`C${h1}:F${h1}`,`A${h2}:B${h2}`,`C${h2}:F${h2}`,`A${sigR}:B${sigR}`,`C${sigR}:F${sigR}`);
  rowsXml += `<row r="${totalRow}" ht="24" customHeight="1">${strC("A"+totalRow,11,"CELKEM BEZ DPH")}${empC("B"+totalRow,11)}${empC("C"+totalRow,11)}${empC("D"+totalRow,11)}${empC("E"+totalRow,11)}<c r="F${totalRow}" s="7"><f>SUM(F${firstItemRow}:F${lastItemRow})</f><v>${sumTotal.toFixed(2)}</v></c></row>`;
  rowsXml += `<row r="${noteRow}" ht="28" customHeight="1">${strC("A"+noteRow,10,"Poznámka: "+(n.note||""))}${empC("B"+noteRow,10)}${empC("C"+noteRow,10)}${empC("D"+noteRow,10)}${empC("E"+noteRow,10)}${empC("F"+noteRow,10)}</row>`;
  rowsXml += `<row r="${h1}" ht="22" customHeight="1">${strC("A"+h1,4,"SPZ vozidla: "+(n.spz||""))}${empC("B"+h1,4)}${strC("C"+h1,4,"Převzal: "+(n.prevzal||""))}${empC("D"+h1,4)}${empC("E"+h1,4)}${empC("F"+h1,4)}</row>`;
  rowsXml += `<row r="${h2}" ht="22" customHeight="1">${strC("A"+h2,4,"Expedoval: "+(n.expedoval||""))}${empC("B"+h2,4)}${strC("C"+h2,4,"Datum předání: "+formatDateCz(n.handoverDate||""))}${empC("D"+h2,4)}${empC("E"+h2,4)}${empC("F"+h2,4)}</row>`;
  rowsXml += `<row r="${sigR}" ht="52" customHeight="1">${strC("A"+sigR,10,"Podpis dodavatele:")}${empC("B"+sigR,10)}${strC("C"+sigR,10,"Podpis odběratele:")}${empC("D"+sigR,10)}${empC("E"+sigR,10)}${empC("F"+sigR,10)}</row>`;

  const sheetXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1:F${sigR}"/><sheetViews><sheetView workbookViewId="0"/></sheetViews><sheetFormatPr defaultRowHeight="18"/><cols><col min="1" max="1" width="6" customWidth="1"/><col min="2" max="2" width="40" customWidth="1"/><col min="3" max="3" width="9" customWidth="1"/><col min="4" max="4" width="8" customWidth="1"/><col min="5" max="5" width="16" customWidth="1"/><col min="6" max="6" width="17" customWidth="1"/></cols><sheetData>${rowsXml}</sheetData><mergeCells count="${merges.length}">${merges.map(r=>`<mergeCell ref="${r}"/>`).join("")}</mergeCells><pageMargins left="0.35" right="0.35" top="0.4" bottom="0.4" header="0.2" footer="0.2"/><pageSetup paperSize="9" scale="68" orientation="landscape"/></worksheet>`;
  const files = [
    { name:"[Content_Types].xml", content:`<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>` },
    { name:"_rels/.rels", content:`<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>` },
    { name:"xl/workbook.xml", content:`<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><bookViews><workbookView/></bookViews><sheets><sheet name="Dodací list" sheetId="1" r:id="rId1"/></sheets><calcPr calcId="124519" fullCalcOnLoad="1"/></workbook>` },
    { name:"xl/_rels/workbook.xml.rels", content:`<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>` },
    { name:"xl/styles.xml", content:`<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="1"><numFmt numFmtId="164" formatCode="#,##0.00\\ &quot;Kč&quot;"/></numFmts><fonts count="3"><font><sz val="10"/><name val="Arial"/></font><font><b/><sz val="10"/><name val="Arial"/></font><font><b/><sz val="15"/><name val="Arial"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFE6E6E6"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="2"><border><left/><right/><top/><bottom/><diagonal/></border><border><left style="thin"><color rgb="FF000000"/></left><right style="thin"><color rgb="FF000000"/></right><top style="thin"><color rgb="FF000000"/></top><bottom style="thin"><color rgb="FF000000"/></bottom><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="12"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment vertical="center"/></xf><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/><xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf><xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf><xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf><xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf><xf numFmtId="164" fontId="1" fillId="2" borderId="1" xfId="0" applyNumberFormat="1" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf><xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf><xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf><xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="top" wrapText="1"/></xf><xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>` },
    { name:"xl/worksheets/sheet1.xml", content:sheetXml }
  ];
  let zipBytes;
  if (window.fflate && fflate.zipSync && fflate.strToU8) {
    const zObj = {};
    for (const f of files) zObj[f.name] = fflate.strToU8(f.content);
    zipBytes = fflate.zipSync(zObj, { level: 6 });
  } else {
    zipBytes = makeZipStore(files);
  }
  const blob = new Blob([zipBytes], { type:"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" });
  const url = URL.createObjectURL(blob), a = document.createElement("a");
  a.href = url; a.download = buildNoteBaseName(n) + ".xlsx"; document.body.appendChild(a); a.click();
  setTimeout(() => { document.body.removeChild(a); URL.revokeObjectURL(url); }, 1000);
}

function switchTab(tab,btn) {
  document.querySelectorAll(".view").forEach(v=>v.classList.remove("active"));
  document.querySelectorAll(".nav-btn").forEach(b=>b.classList.remove("active"));
  document.getElementById("view-"+tab).classList.add("active");
  if(btn) btn.classList.add("active");
  if(tab==="materials") renderMaterials();
  if(tab==="history") { populateHistoryMonths(); renderHistory(); }
  if(tab==="settings") renderSettings();
}
const openModal = id => document.getElementById(id).classList.add("open");
const closeModal = id => document.getElementById(id).classList.remove("open");

window.handleAndroidBack = () => {
  if (previewOverlay.classList.contains("open")) { closePreview(); return true; }
  const m = document.querySelectorAll(".modal-backdrop.open");
  if (m.length) { m.forEach(x=>x.classList.remove("open")); return true; }
  return false;
};

if (!isAndroid) {
  document.getElementById("appShell").style.display = "none";
  document.getElementById("loginGate").classList.add("open");
  document.getElementById("autoBackupCard").style.display = "none";
} else {
  document.getElementById("appShell").style.display = "block";
  document.getElementById("loginGate").classList.remove("open");
}

const viewEditor = document.getElementById("view-editor");
viewEditor.addEventListener("input", saveDraft);
viewEditor.addEventListener("change", saveDraft);

loadDatabase();
loadDraftOrNew();
initFirebase();
