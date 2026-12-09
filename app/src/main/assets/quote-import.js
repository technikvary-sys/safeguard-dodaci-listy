function parseCzNum(raw) {
  if (raw === null || raw === undefined) return null;
  if (typeof raw === "number") return isNaN(raw) ? null : raw;
  const s = String(raw).replace(/\u00A0/g, " ").replace(/Kč/gi, "").replace(/\s+/g, "").replace(",", ".").trim();
  if (!s || !/^-?\d+(\.\d+)?$/.test(s)) return null;
  const n = Number(s);
  return isNaN(n) ? null : n;
}

function cleanQuoteCustomerText(lines) {
  const skip = /^(cctv|ezs|pzts|ezs\s*\/\s*cctv|cenov[áa]\s+kalkulace|zabezpe[čc]ovac[íi]ho|syst[ée]mu|safeguard|a\.s\.|uveden[áa]\s+cena)/i;
  const kept = lines
    .map(s => s.trim())
    .filter(s => s && !skip.test(s) && !/\bkč\b/i.test(s) && !/^\d[\d\s.,]*$/.test(s));
  return kept.join(", ").trim();
}

window.parseQuoteExcel = async function(buf) {
  if (!window.ExcelJS) await loadScript("https://cdn.jsdelivr.net/npm/exceljs@4.4.0/dist/exceljs.min.js");
  const wb = new ExcelJS.Workbook();
  await wb.xlsx.load(buf);
  const ws = wb.worksheets[0];
  if (!ws) throw new Error("Sešit je prázdný.");

  const cellText = cell => {
    if (!cell) return "";
    let v = cell.value;
    if (v && typeof v === "object") {
      if (v.richText) return v.richText.map(r => r.text).join("");
      if (v.result !== undefined) v = v.result;
      else if (v.text !== undefined) v = v.text;
    }
    return v === null || v === undefined ? "" : String(v).trim();
  };

  let hdrRow = -1, colPopis = 2, colTyp = 3, colKus = 4, colCenaKus = 5, colCenaInst = 7;
  for (let r = 1; r <= Math.min(35, ws.rowCount); r++) {
    const row = ws.getRow(r);
    let foundPopis = 0, foundTypOrKus = 0;
    row.eachCell({ includeEmpty: false }, (cell, cIdx) => {
      const t = cellText(cell).toLowerCase();
      if ((t.includes("popis") || t.includes("název")) && !t.includes("cena")) foundPopis = cIdx;
      if (t === "typ") colTyp = cIdx;
      if (!t.includes("cena") && (t.includes("kus") || t.includes("/m") || t.includes("počet"))) { colKus = cIdx; foundTypOrKus = cIdx; }
      if (t.includes("cena") && t.includes("kus")) colCenaKus = cIdx;
      if (t.includes("instalace")) colCenaInst = cIdx;
    });
    if (foundPopis && (foundTypOrKus || colTyp)) { hdrRow = r; colPopis = foundPopis; break; }
  }
  if (hdrRow < 0) throw new Error("Hlavička tabulky (popis / typ / kusů) nebyla nalezena.");

  if (hdrRow + 1 <= ws.rowCount) {
    ws.getRow(hdrRow + 1).eachCell({ includeEmpty: false }, (cell, cIdx) => {
      const t = cellText(cell).toLowerCase();
      if (!t.includes("cena") && (t === "/m" || t.includes("kus"))) colKus = cIdx;
      if (t.includes("instalace")) colCenaInst = cIdx;
    });
  }

  const custLines = [];
  for (let r = 1; r < hdrRow; r++) {
    ws.getRow(r).eachCell({ includeEmpty: false }, (cell, cIdx) => {
      if (cIdx >= colKus) {
        const t = cellText(cell);
        if (t) t.split(/\r?\n/).forEach(l => custLines.push(l));
      }
    });
  }
  const customerName = cleanQuoteCustomerText(custLines);

  const items = [];
  let totalInst = 0;
  for (let r = hdrRow + 1; r <= ws.rowCount; r++) {
    const row = ws.getRow(r);
    const popis = cellText(row.getCell(colPopis));
    const typ = cellText(row.getCell(colTyp));
    const low = (popis + " " + typ).toLowerCase();
    if (low.includes("cena celkem za") || low.includes("celková cena")) break;

    const inst = parseCzNum(cellText(row.getCell(colCenaInst)));
    if (inst && inst > 0) totalInst = round2(totalInst + inst);
    if (!popis && !typ) continue;

    const qty = parseCzNum(cellText(row.getCell(colKus)));
    const price = parseCzNum(cellText(row.getCell(colCenaKus)));
    const name = (popis && typ) ? `${popis} (${typ})` : (popis || typ);
    items.push({ name, qty: (qty && qty > 0) ? round2(qty) : 1, unit: "ks", price: price !== null ? round2(price) : "" });
  }
  if (totalInst > 0) items.push({ name: "Montážní a instalační práce", qty: 1, unit: "kpl", price: totalInst });
  return { customerName, items };
};

window.parseQuotePdf = async function(buf) {
  if (!window.pdfjsLib) await loadScript("https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.min.js");
  const pdf = await pdfjsLib.getDocument({ data: new Uint8Array(buf), disableWorker: true }).promise;
  const items = [];
  let customerName = "", totalInst = 0, colBounds = null, sawAnyText = false;

  for (let pNum = 1; pNum <= pdf.numPages; pNum++) {
    const page = await pdf.getPage(pNum), vp = page.getViewport({ scale: 1 }), tc = await page.getTextContent();
    const rawItems = [];
    for (const it of tc.items) {
      const str = (it.str || "").trim();
      if (!str) continue;
      const x = it.transform[4], y = it.transform[5], cx = x + (it.width || 0) / 2;
      if (rawItems.some(o => o.str === str && Math.abs(o.x - x) < 4 && Math.abs(o.y - y) < 4)) continue;
      rawItems.push({ str, x, y, cx });
    }
    if (rawItems.length > 0) sawAnyText = true;

    let hdrY = null, minHdrY = null;
    const popisHit = rawItems.find(it => /\bpopis\b/i.test(it.str) && rawItems.some(o => Math.abs(o.y - it.y) <= 20 && /\btyp\b|kus/i.test(o.str)));
    if (popisHit) {
      hdrY = popisHit.y;
      const hdrItems = rawItems.filter(it =>
        it.y <= hdrY + 10 &&
        it.y >= hdrY - 20 &&
        /popis|typ|kus|\/m|cena|materi|celkem|instal/i.test(it.str)
      );
      minHdrY = Math.min(...hdrItems.map(it => it.y));
      const xPopis = popisHit.cx;
      const xTyp = hdrItems.find(it => /\btyp\b/i.test(it.str))?.cx || (xPopis + 140);
      const xKus = hdrItems.find(it => it.cx > xTyp + 10 && /kus|\/m/i.test(it.str))?.cx || (xTyp + 80);
      const xCenaKus = hdrItems.find(it => it.cx > xKus + 15 && (/cena\s*kus|\bkus\b/i.test(it.str)))?.cx || (xKus + 50);
      const xCenaCelkem = hdrItems.find(it => it.cx > xCenaKus + 10 && /celkem/i.test(it.str))?.cx || (xCenaKus + 55);
      const xCenaInst = hdrItems.find(it => it.cx > xCenaCelkem + 10 && /instalace/i.test(it.str))?.cx || (xCenaCelkem + 55);
      colBounds = {
        b1: (xPopis + xTyp) / 2, b2: (xTyp + xKus) / 2, b3: (xKus + xCenaKus) / 2,
        b4: (xCenaKus + xCenaCelkem) / 2, b5: (xCenaCelkem + xCenaInst) / 2
      };

      if (pNum === 1 && !customerName) {
        const boxItems = rawItems.filter(it => it.y > hdrY + 25 && it.x > vp.width * 0.50).sort((a,b) => b.y - a.y || a.x - b.x);
        const boxRows = [];
        for (const it of boxItems) {
          const row = boxRows.find(r => Math.abs(r.y - it.y) <= 5);
          if (row) row.parts.push(it); else boxRows.push({ y: it.y, parts: [it] });
        }
        customerName = cleanQuoteCustomerText(boxRows.map(r => r.parts.sort((a,b)=>a.x-b.x).map(p=>p.str).join(" ")));
      }
    }
    if (!colBounds) continue;

    const maxY = minHdrY !== null ? minHdrY - 2 : vp.height;
    const footItem = rawItems.find(it => it.y < maxY && /cena\s+celkem\s+za\s+polo|celkov[áa]\s+cena/i.test(it.str));
    const minY = footItem ? footItem.y + 8 : 0;

    const bodyItems = rawItems.filter(it => it.y < maxY && it.y > minY).sort((a,b) => b.y - a.y || a.x - b.x);
    const rows = [];
    for (const it of bodyItems) {
      const row = rows.find(r => Math.abs(r.y - it.y) <= 4.5);
      if (row) row.parts.push(it); else rows.push({ y: it.y, parts: [it] });
    }

    for (const row of rows) {
      const cols = [[], [], [], [], [], []];
      row.parts.sort((a,b) => a.x - b.x).forEach(it => {
        if (it.cx < colBounds.b1) cols[0].push(it.str);
        else if (it.cx < colBounds.b2) cols[1].push(it.str);
        else if (it.cx < colBounds.b3) cols[2].push(it.str);
        else if (it.cx < colBounds.b4) cols[3].push(it.str);
        else if (it.cx < colBounds.b5) cols[4].push(it.str);
        else cols[5].push(it.str);
      });

      const instUnique = Array.from(new Set(cols[5])).filter(s => !/\bkč\b/i.test(s));
      const inst = parseCzNum(instUnique.join(""));
      if (inst && inst > 0) totalInst = round2(totalInst + inst);

      const popis = cols[0].join(" ").trim(), typ = cols[1].join(" ").trim();
      if (!popis && !typ) continue;
      if (/^(popis|typ|\/m|materiál|instalace)$/i.test(popis) && !cols[2].length) continue;

      const qty = parseCzNum(cols[2].join(""));
      const price = parseCzNum(cols[3].join(""));
      const name = (popis && typ) ? `${popis} (${typ})` : (popis || typ);
      items.push({ name, qty: (qty && qty > 0) ? round2(qty) : 1, unit: "ks", price: price !== null ? round2(price) : "" });
    }
    if (footItem) break;
  }
  if (!sawAnyText) throw new Error("Tento PDF soubor neobsahuje text (jen obrázek). Nahrajte originální Excel (.xlsx) nebo textové PDF.");
  if (totalInst > 0) items.push({ name: "Montážní a instalační práce", qty: 1, unit: "kpl", price: totalInst });
  return { customerName, items };
};
