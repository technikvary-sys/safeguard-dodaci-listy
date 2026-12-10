package cz.safeguard.dodacilist

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.Normalizer
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ExportHelper {

    fun buildSafeBaseName(note: JSONObject): String {
        val pco = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }.trim()
        val custName = note.optJSONObject("customer")?.optString("name", "")?.trim() ?: ""
        val rawDate = note.optString("date", "").trim()
        val datePart = formatDateCz(rawDate).ifBlank {
            formatDateCz(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
        }
        val prefixRaw = when {
            pco.isNotEmpty() && custName.isNotEmpty() -> "DL_PCO_${pco}_${custName.take(22)}"
            pco.isNotEmpty() -> "DL_PCO_$pco"
            custName.isNotEmpty() -> "DL_${custName.take(25)}"
            else -> "DL"
        }
        val ascii = Normalizer.normalize(prefixRaw, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        val prefix = ascii
            .replace(Regex("[/\\\\]"), "-")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.', '-')
            .ifBlank { "DL" }
        return "${prefix}_$datePart"
    }

    fun generateDeliveryNoteXlsx(note: JSONObject, settings: JSONObject, outFile: File) {
        val dateStr = formatDateCz(note.optString("date", ""))
        val pcoStr = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }

        val supName = settings.optString("companyName", "")
        val supAddr = settings.optString("companyAddress", "")
        val supContact = settings.optString("companyContact", "")
        val supIco = settings.optString("companyIco", "")
        val supDic = if (settings.optBoolean("showDic", false)) settings.optString("companyDic", "") else ""

        val supBlock = buildString {
            append(supName)
            if (supAddr.isNotBlank()) append("\n$supAddr")
            if (supContact.isNotBlank()) append("\n$supContact")
            append("\nIČO: $supIco")
            if (supDic.isNotBlank()) append("\nDIČ: $supDic")
        }

        val cust = note.optJSONObject("customer") ?: JSONObject()
        val custName = cust.optString("name", "").ifBlank { "—" }
        val custAddr = cust.optString("address", "")
        val custEmail = cust.optString("email", "")
        val custIco = cust.optString("ico", "")
        val custDic = cust.optString("dic", "")

        val custBlock = buildString {
            append(custName)
            if (custAddr.isNotBlank()) append("\n$custAddr")
            if (custEmail.isNotBlank()) append("\n$custEmail")
            append(if (custIco.isNotBlank()) "\nIČO: $custIco" else "\nIČO:")
            if (custDic.isNotBlank()) append("\nDIČ: $custDic")
        }

        val items = note.optJSONArray("items") ?: JSONArray()
        val totalRows = max(12, items.length())

        val sharedStrings = mutableListOf<String>()
        val sharedMap = mutableMapOf<String, Int>()
        var strTotalCount = 0

        val merges = mutableListOf<String>()
        val rowsXml = StringBuilder()

        fun strCell(ref: String, style: Int, value: String): String {
            strTotalCount++
            val idx = sharedMap.getOrPut(value) {
                sharedStrings.add(value)
                sharedStrings.size - 1
            }
            return """<c r="$ref" s="$style" t="s"><v>$idx</v></c>"""
        }

        fun emptyCell(ref: String, style: Int): String = """<c r="$ref" s="$style"/>"""
        fun numCell(ref: String, style: Int, value: String): String = """<c r="$ref" s="$style"><v>$value</v></c>"""
        fun formulaValCell(ref: String, style: Int, formula: String, cachedVal: String): String {
            return """<c r="$ref" s="$style"><f>$formula</f><v>$cachedVal</v></c>"""
        }

        merges.add("A1:F1")
        rowsXml.append("""<row r="1" ht="26" customHeight="1">""")
        rowsXml.append(strCell("A1", 1, "DODACÍ LIST"))
        rowsXml.append(emptyCell("B1", 1))
        rowsXml.append(emptyCell("C1", 1))
        rowsXml.append(emptyCell("D1", 1))
        rowsXml.append(emptyCell("E1", 1))
        rowsXml.append(emptyCell("F1", 1))
        rowsXml.append("</row>")

        rowsXml.append("""<row r="2" ht="8" customHeight="1"/>""")

        merges.add("A3:B3")
        merges.add("C3:F3")
        rowsXml.append("""<row r="3" ht="20" customHeight="1">""")
        rowsXml.append(strCell("A3", 8, "DODAVATEL:"))
        rowsXml.append(emptyCell("B3", 8))
        rowsXml.append(strCell("C3", 8, "ODBĚRATEL:"))
        rowsXml.append(emptyCell("D3", 8))
        rowsXml.append(emptyCell("E3", 8))
        rowsXml.append(emptyCell("F3", 8))
        rowsXml.append("</row>")

        merges.add("A4:B4")
        merges.add("C4:F4")
        rowsXml.append("""<row r="4" ht="78" customHeight="1">""")
        rowsXml.append(strCell("A4", 10, supBlock))
        rowsXml.append(emptyCell("B4", 10))
        rowsXml.append(strCell("C4", 10, custBlock))
        rowsXml.append(emptyCell("D4", 10))
        rowsXml.append(emptyCell("E4", 10))
        rowsXml.append(emptyCell("F4", 10))
        rowsXml.append("</row>")

        merges.add("A5:B5")
        merges.add("C5:F5")
        rowsXml.append("""<row r="5" ht="20" customHeight="1">""")
        rowsXml.append(strCell("A5", 12, "Datum vystavení: $dateStr"))
        rowsXml.append(emptyCell("B5", 12))
        rowsXml.append(strCell("C5", 12, "Číslo PCO: $pcoStr"))
        rowsXml.append(emptyCell("D5", 12))
        rowsXml.append(emptyCell("E5", 12))
        rowsXml.append(emptyCell("F5", 12))
        rowsXml.append("</row>")

        rowsXml.append("""<row r="6" ht="8" customHeight="1"/>""")

        rowsXml.append("""<row r="7" ht="28" customHeight="1">""")
        rowsXml.append(strCell("A7", 3, "Pol."))
        rowsXml.append(strCell("B7", 3, "Druh dodávky"))
        rowsXml.append(strCell("C7", 3, "Počet"))
        rowsXml.append(strCell("D7", 3, "Jedn."))
        rowsXml.append(strCell("E7", 3, "Cena za j.\nbez DPH (Kč)"))
        rowsXml.append(strCell("F7", 3, "Cena celkem\nbez DPH (Kč)"))
        rowsXml.append("</row>")

        val firstItemRow = 8
        var sumTotal = 0.0
        for (i in 0 until totalRows) {
            val r = firstItemRow + i
            val it = if (i < items.length()) items.optJSONObject(i) else null
            rowsXml.append("""<row r="$r" ht="20" customHeight="1">""")
            if (it != null) {
                val name = it.optString("name", "")
                val qty = it.optDouble("qty", 0.0)
                val unit = it.optString("unit", "")
                val price = parseOptionalDouble(it, "price")
                val qtyXml = if (qty % 1.0 == 0.0) qty.toLong().toString() else String.format(Locale.US, "%.2f", qty)
                val lineRes = if (price != null) {
                    val lt = ((qty * price) * 100.0).roundToInt() / 100.0
                    sumTotal = ((sumTotal + lt) * 100.0).roundToInt() / 100.0
                    lt
                } else 0.0

                rowsXml.append(numCell("A$r", 5, "${i + 1}"))
                rowsXml.append(strCell("B$r", 4, name))
                rowsXml.append(numCell("C$r", 5, qtyXml))
                rowsXml.append(strCell("D$r", 5, unit))
                if (price != null) {
                    rowsXml.append(numCell("E$r", 6, String.format(Locale.US, "%.2f", price)))
                } else {
                    rowsXml.append(emptyCell("E$r", 6))
                }
                rowsXml.append(formulaValCell("F$r", 6, "ROUND(C$r*E$r,2)", String.format(Locale.US, "%.2f", lineRes)))
            } else {
                rowsXml.append(emptyCell("A$r", 5))
                rowsXml.append(emptyCell("B$r", 4))
                rowsXml.append(emptyCell("C$r", 5))
                rowsXml.append(emptyCell("D$r", 5))
                rowsXml.append(emptyCell("E$r", 6))
                rowsXml.append(emptyCell("F$r", 6))
            }
            rowsXml.append("</row>")
        }

        val lastItemRow = firstItemRow + totalRows - 1
        val totalRow = lastItemRow + 1
        merges.add("A$totalRow:E$totalRow")
        rowsXml.append("""<row r="$totalRow" ht="24" customHeight="1">""")
        rowsXml.append(strCell("A$totalRow", 11, "CELKEM BEZ DPH (Kč)"))
        rowsXml.append(emptyCell("B$totalRow", 11))
        rowsXml.append(emptyCell("C$totalRow", 11))
        rowsXml.append(emptyCell("D$totalRow", 11))
        rowsXml.append(emptyCell("E$totalRow", 11))
        rowsXml.append(formulaValCell("F$totalRow", 7, "SUM(F$firstItemRow:F$lastItemRow)", String.format(Locale.US, "%.2f", sumTotal)))
        rowsXml.append("</row>")

        val noteRow = totalRow + 1
        val rawNote = note.optString("note", "").trim()
        merges.add("A$noteRow:F$noteRow")
        rowsXml.append("""<row r="$noteRow" ht="28" customHeight="1">""")
        rowsXml.append(strCell("A$noteRow", 10, "Poznámka: $rawNote"))
        rowsXml.append(emptyCell("B$noteRow", 10))
        rowsXml.append(emptyCell("C$noteRow", 10))
        rowsXml.append(emptyCell("D$noteRow", 10))
        rowsXml.append(emptyCell("E$noteRow", 10))
        rowsXml.append(emptyCell("F$noteRow", 10))
        rowsXml.append("</row>")

        val handRow1 = noteRow + 1
        val handRow2 = noteRow + 2
        val spz = note.optString("spz", "")
        val prevzal = note.optString("prevzal", "")
        val expedoval = note.optString("expedoval", "")
        val handDate = formatDateCz(note.optString("handoverDate", ""))

        merges.add("A$handRow1:B$handRow1")
        merges.add("C$handRow1:F$handRow1")
        rowsXml.append("""<row r="$handRow1" ht="22" customHeight="1">""")
        rowsXml.append(strCell("A$handRow1", 4, "SPZ vozidla: $spz"))
        rowsXml.append(emptyCell("B$handRow1", 4))
        rowsXml.append(strCell("C$handRow1", 4, "Převzal: $prevzal"))
        rowsXml.append(emptyCell("D$handRow1", 4))
        rowsXml.append(emptyCell("E$handRow1", 4))
        rowsXml.append(emptyCell("F$handRow1", 4))
        rowsXml.append("</row>")

        merges.add("A$handRow2:B$handRow2")
        merges.add("C$handRow2:F$handRow2")
        rowsXml.append("""<row r="$handRow2" ht="22" customHeight="1">""")
        rowsXml.append(strCell("A$handRow2", 4, "Expedoval: $expedoval"))
        rowsXml.append(emptyCell("B$handRow2", 4))
        rowsXml.append(strCell("C$handRow2", 4, "Datum předání: $handDate"))
        rowsXml.append(emptyCell("D$handRow2", 4))
        rowsXml.append(emptyCell("E$handRow2", 4))
        rowsXml.append(emptyCell("F$handRow2", 4))
        rowsXml.append("</row>")

        val sigRow = handRow2 + 1
        merges.add("A$sigRow:B$sigRow")
        merges.add("C$sigRow:F$sigRow")
        rowsXml.append("""<row r="$sigRow" ht="52" customHeight="1">""")
        rowsXml.append(strCell("A$sigRow", 10, "Podpis dodavatele:"))
        rowsXml.append(emptyCell("B$sigRow", 10))
        rowsXml.append(strCell("C$sigRow", 10, "Podpis odběratele:"))
        rowsXml.append(emptyCell("D$sigRow", 10))
        rowsXml.append(emptyCell("E$sigRow", 10))
        rowsXml.append(emptyCell("F$sigRow", 10))
        rowsXml.append("</row>")

        val mergesXml = merges.joinToString("") { """<mergeCell ref="$it"/>""" }
        val siItems = sharedStrings.joinToString("") { s -> """<si><t xml:space="preserve">${xmlEsc(s)}</t></si>""" }
        val createdIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())

        val sheetXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetPr><pageSetUpPr/></sheetPr>
  <dimension ref="A1:F$sigRow"/>
  <sheetViews><sheetView tabSelected="1" workbookViewId="0"/></sheetViews>
  <sheetFormatPr defaultRowHeight="18"/>
  <cols>
    <col min="1" max="1" width="6" customWidth="1"/>
    <col min="2" max="2" width="40" customWidth="1"/>
    <col min="3" max="3" width="9" customWidth="1"/>
    <col min="4" max="4" width="8" customWidth="1"/>
    <col min="5" max="5" width="16" customWidth="1"/>
    <col min="6" max="6" width="17" customWidth="1"/>
  </cols>
  <sheetData>$rowsXml</sheetData>
  <mergeCells count="${merges.size}">$mergesXml</mergeCells>
  <pageMargins left="0.35" right="0.35" top="0.4" bottom="0.4" header="0.2" footer="0.2"/>
  <pageSetup paperSize="9" scale="68" orientation="landscape"/>
</worksheet>"""

        val sharedStringsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="$strTotalCount" uniqueCount="${sharedStrings.size}">$siItems</sst>"""

        val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-officedocument.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
  <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
</Types>"""

        val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>"""

        val corePropsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <dc:creator>SAFEGUARD SERVICE</dc:creator>
  <dcterms:created xsi:type="dcterms:W3CDTF">$createdIso</dcterms:created>
  <dcterms:modified xsi:type="dcterms:W3CDTF">$createdIso</dcterms:modified>
</cp:coreProperties>"""

        val appPropsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
  <Application>SAFEGUARD Dodaci listy</Application>
</Properties>"""

        val workbookXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <bookViews><workbookView/></bookViews>
  <sheets>
    <sheet name="Dodací list" sheetId="1" r:id="rId1"/>
  </sheets>
  <calcPr calcId="124519" fullCalcOnLoad="1"/>
</workbook>"""

        val workbookRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
</Relationships>"""

        val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="3">
    <font><sz val="10"/><family val="2"/><name val="Arial"/></font>
    <font><b/><sz val="10"/><family val="2"/><name val="Arial"/></font>
    <font><b/><sz val="15"/><family val="2"/><name val="Arial"/></font>
  </fonts>
  <fills count="3">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFE6E6E6"/><bgColor indexed="64"/></patternFill></fill>
  </fills>
  <borders count="2">
    <border><left/><right/><top/><bottom/><diagonal/></border>
    <border>
      <left style="thin"><color rgb="FF000000"/></left>
      <right style="thin"><color rgb="FF000000"/></right>
      <top style="thin"><color rgb="FF000000"/></top>
      <bottom style="thin"><color rgb="FF000000"/></bottom>
      <diagonal/>
    </border>
  </borders>
  <cellStyleXfs count="1">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
  </cellStyleXfs>
  <cellXfs count="13">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
    <xf numFmtId="4" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="4" fontId="1" fillId="2" borderId="1" xfId="0" applyNumberFormat="1" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="top" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
  </cellXfs>
  <cellStyles count="1">
    <cellStyle name="Normal" xfId="0" builtinId="0"/>
  </cellStyles>
  <dxfs count="0"/>
  <tableStyles count="0" defaultTableStyle="TableStyleMedium2" defaultPivotStyle="PivotStyleLight16"/>
</styleSheet>"""

        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun addEntry(path: String, content: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            addEntry("[Content_Types].xml", contentTypesXml)
            addEntry("_rels/.rels", rootRelsXml)
            addEntry("docProps/core.xml", corePropsXml)
            addEntry("docProps/app.xml", appPropsXml)
            addEntry("xl/workbook.xml", workbookXml)
            addEntry("xl/_rels/workbook.xml.rels", workbookRelsXml)
            addEntry("xl/styles.xml", stylesXml)
            addEntry("xl/sharedStrings.xml", sharedStringsXml)
            addEntry("xl/worksheets/sheet1.xml", sheetXml)
        }
    }

    fun generateDeliveryNotePdf(note: JSONObject, settings: JSONObject, outFile: File) {
        val pageW = 595
        val pageH = 842
        val left = 28f
        val right = pageW - 28f
        val contentW = right - left
        val bottomLimit = pageH - 28f

        val pdf = PdfDocument()
        try {
            var pageNum = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
            var canvas = page.canvas
            var y = 28f

            val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.FILL }
            val strokeThick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 1.5f }
            val strokeThin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(68, 68, 68); style = Paint.Style.STROKE; strokeWidth = 0.6f }
            val fillGrayHeader = Paint().apply { color = Color.rgb(230, 230, 230); style = Paint.Style.FILL }
            val fillStripe = Paint().apply { color = Color.rgb(247, 247, 247); style = Paint.Style.FILL }
            val fillWhite = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }

            val tpRegular = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) } }
            val tpBold = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) } }

            val logoBmp = decodeDataUrlBitmap(settings.optString("companyLogo", ""))
            val hasLogo = logoBmp != null && logoBmp.width > 0 && logoBmp.height > 0
            var titleX = left
            if (hasLogo && logoBmp != null) {
                val maxLogoW = 95f
                val maxLogoH = 26f
                val sc = min(maxLogoW / logoBmp.width.toFloat(), maxLogoH / logoBmp.height.toFloat())
                val lw = logoBmp.width * sc
                val lh = logoBmp.height * sc
                val ly = y + (26f - lh) / 2f
                canvas.drawBitmap(logoBmp, null, RectF(left, ly, left + lw, ly + lh), blackPaint)
                logoBmp.recycle()
                titleX = left + lw + 10f
            }

            canvas.drawText("DODACÍ LIST", titleX, y + 19f, tpBold(if (hasLogo) 18f else 19.5f))
            y += 30f

            val halfW = contentW / 2f
            val pad = 8f
            val partyTextW = (halfW - pad * 2).toInt()

            val supName = settings.optString("companyName", "")
            val supAddr = settings.optString("companyAddress", "")
            val supContact = settings.optString("companyContact", "")
            val supIco = settings.optString("companyIco", "")
            val supDic = if (settings.optBoolean("showDic", false)) settings.optString("companyDic", "") else ""

            val cust = note.optJSONObject("customer") ?: JSONObject()
            val custName = cust.optString("name", "").ifBlank { "—" }
            val custAddr = cust.optString("address", "")
            val custEmail = cust.optString("email", "")
            val custIco = cust.optString("ico", "")
            val custDic = cust.optString("dic", "")

            val supNameLay = makeLayout(supName, tpBold(10.5f), partyTextW)
            val supAddrLay = makeLayout(supAddr, tpRegular(9f), partyTextW)
            val supContactLay = if (supContact.isNotBlank()) makeLayout(supContact, tpRegular(8f), partyTextW) else null
            val supIdText = buildString {
                append("IČO: $supIco")
                if (supDic.isNotBlank()) append("\nDIČ: $supDic")
            }
            val supIdLay = makeLayout(supIdText, tpRegular(9f), partyTextW)

            val custNameLay = makeLayout(custName, tpBold(10.5f), partyTextW)
            val custAddrLay = makeLayout(custAddr, tpRegular(9f), partyTextW)
            val custEmailLay = if (custEmail.isNotBlank()) makeLayout(custEmail, tpRegular(8f), partyTextW) else null
            val custIdText = buildString {
                append(if (custIco.isNotBlank()) "IČO: $custIco" else "IČO:")
                if (custDic.isNotBlank()) append("\nDIČ: $custDic")
            }
            val custIdLay = makeLayout(custIdText, tpRegular(9f), partyTextW)

            val leftContentH = 14f + supNameLay.height + supAddrLay.height + (supContactLay?.height ?: 0) + 12f + supIdLay.height
            val rightContentH = 14f + custNameLay.height + custAddrLay.height + (custEmailLay?.height ?: 0) + 12f + custIdLay.height
            val partiesH = max(88f, max(leftContentH, rightContentH) + pad * 2)

            val partiesRect = RectF(left, y, right, y + partiesH)
            canvas.drawRoundRect(partiesRect, 7f, 7f, fillWhite)
            canvas.drawRoundRect(partiesRect, 7f, 7f, strokeThick)
            canvas.drawLine(left + halfW, y, left + halfW, y + partiesH, strokeThick)

            var py = y + pad
            canvas.drawText("DODAVATEL:", left + pad, py + 8f, tpBold(8.5f))
            py += 12f
            drawLayout(canvas, supNameLay, left + pad, py); py += supNameLay.height + 2f
            drawLayout(canvas, supAddrLay, left + pad, py); py += supAddrLay.height + 2f
            if (supContactLay != null) drawLayout(canvas, supContactLay, left + pad, py)
            drawLayout(canvas, supIdLay, left + pad, y + partiesH - pad - supIdLay.height)

            py = y + pad
            canvas.drawText("ODBĚRATEL:", left + halfW + pad, py + 8f, tpBold(8.5f))
            py += 12f
            drawLayout(canvas, custNameLay, left + halfW + pad, py); py += custNameLay.height + 2f
            drawLayout(canvas, custAddrLay, left + halfW + pad, py); py += custAddrLay.height + 2f
            if (custEmailLay != null) drawLayout(canvas, custEmailLay, left + halfW + pad, py)
            drawLayout(canvas, custIdLay, left + halfW + pad, y + partiesH - pad - custIdLay.height)

            y += partiesH + 6f

            val dateStr = formatDateCz(note.optString("date", ""))
            val pcoStr = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }
            drawLabelValue(canvas, "Datum vystavení: ", dateStr, left + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            drawLabelValue(canvas, "Číslo PCO: ", pcoStr, left + halfW + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            y += 15f

            val colRatios = floatArrayOf(0.06f, 0.43f, 0.10f, 0.08f, 0.16f, 0.17f)
            val colWidths = colRatios.map { it * contentW }.toFloatArray()
            val colStarts = FloatArray(colWidths.size + 1).apply {
                this[0] = left
                for (i in colWidths.indices) this[i + 1] = this[i] + colWidths[i]
            }

            fun drawTableHeader(c: Canvas, startY: Float): Float {
                val hdrH = 26f
                c.drawRect(left, startY, right, startY + hdrH, fillGrayHeader)
                c.drawLine(left, startY, right, startY, strokeThick)
                c.drawLine(left, startY + hdrH, right, startY + hdrH, strokeThick)
                c.drawLine(left, startY, left, startY + hdrH, strokeThick)
                c.drawLine(right, startY, right, startY + hdrH, strokeThick)
                for (i in 1 until colWidths.size) {
                    c.drawLine(colStarts[i], startY, colStarts[i], startY + hdrH, strokeThin)
                }
                val titles = arrayOf("Pol.", "Druh dodávky", "Počet", "Jedn.", "Cena za j.\nbez DPH", "Cena celkem\nbez DPH")
                val hdrPaint = tpBold(8.4f)
                for (i in titles.indices) {
                    val lay = makeLayout(titles[i], hdrPaint, max(10, (colWidths[i] - 4f).toInt()), Layout.Alignment.ALIGN_CENTER)
                    val ty = startY + (hdrH - lay.height) / 2f
                    drawLayout(c, lay, colStarts[i] + 2f, ty)
                }
                return startY + hdrH
            }

            y = drawTableHeader(canvas, y)

            val items = note.optJSONArray("items") ?: JSONArray()
            val totalRows = max(12, items.length())
            var baseTotal = 0.0
            var anyPriced = false

            val cellTextPaint = tpRegular(8.8f)
            val cellCenterPaint = tpRegular(8.8f).apply { textAlign = Paint.Align.CENTER }
            val cellRightPaint = tpRegular(8.8f).apply { textAlign = Paint.Align.RIGHT }

            for (i in 0 until totalRows) {
                val it = if (i < items.length()) items.optJSONObject(i) else null
                val name = it?.optString("name", "") ?: ""
                val nameLay = if (name.isNotBlank()) makeLayout(name, cellTextPaint, max(20, (colWidths[1] - 8f).toInt())) else null
                val rowH = max(18.5f, (nameLay?.height ?: 0) + 6f)

                if (y + rowH > bottomLimit - 10f) {
                    pdf.finishPage(page)
                    pageNum++
                    page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                    canvas = page.canvas
                    y = 28f
                    y = drawTableHeader(canvas, y)
                }

                if (i % 2 == 1) canvas.drawRect(left, y, right, y + rowH, fillStripe) else canvas.drawRect(left, y, right, y + rowH, fillWhite)
                canvas.drawLine(left, y + rowH, right, y + rowH, strokeThin)
                canvas.drawLine(left, y, left, y + rowH, strokeThick)
                canvas.drawLine(right, y, right, y + rowH, strokeThick)
                for (cIdx in 1 until colWidths.size) canvas.drawLine(colStarts[cIdx], y, colStarts[cIdx], y + rowH, strokeThin)

                if (it != null) {
                    val qty = it.optDouble("qty", 0.0)
                    val unit = it.optString("unit", "")
                    val price = parseOptionalDouble(it, "price")
                    val lineTotal = if (price != null) {
                        val lt = ((qty * price) * 100.0).roundToInt() / 100.0
                        baseTotal = ((baseTotal + lt) * 100.0).roundToInt() / 100.0
                        anyPriced = true
                        lt
                    } else null

                    val textBaseY = y + rowH / 2f + 3f
                    canvas.drawText("${i + 1}", (colStarts[0] + colStarts[1]) / 2f, textBaseY, cellCenterPaint)
                    if (nameLay != null) drawLayout(canvas, nameLay, colStarts[1] + 4f, y + (rowH - nameLay.height) / 2f)
                    canvas.drawText(fmtNum(qty), (colStarts[2] + colStarts[3]) / 2f, textBaseY, cellCenterPaint)
                    canvas.drawText(unit, (colStarts[3] + colStarts[4]) / 2f, textBaseY, cellCenterPaint)
                    if (price != null && lineTotal != null) {
                        canvas.drawText(fmtKc(price), colStarts[5] - 4f, textBaseY, cellRightPaint)
                        canvas.drawText(fmtKc(lineTotal), colStarts[6] - 4f, textBaseY, cellRightPaint)
                    }
                }
                y += rowH
            }

            val totalRowH = 22f
            val leftColW = contentW * 0.56f
            val splitX = left + leftColW
            val rightColW = contentW - leftColW

            val rawNote = note.optString("note", "").trim()
            val noteLay = makeLayout("Poznámka: $rawNote", tpRegular(8.8f), (leftColW - 12f).toInt())
            val noteBoxH = max(28f, noteLay.height + 10f)
            val handoverH = 38f
            val bottomH = max(noteBoxH + handoverH, 82f)

            if (y + totalRowH + bottomH > bottomLimit) {
                pdf.finishPage(page)
                pageNum++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                canvas = page.canvas
                y = 28f
            }

            canvas.drawRect(left, y, right, y + totalRowH, fillGrayHeader)
            canvas.drawLine(left, y, right, y, strokeThick)
            canvas.drawLine(left, y + totalRowH, right, y + totalRowH, strokeThick)
            canvas.drawLine(left, y, left, y + totalRowH, strokeThick)
            canvas.drawLine(right, y, right, y + totalRowH, strokeThick)
            canvas.drawLine(colStarts[5], y, colStarts[5], y + totalRowH, strokeThin)

            val totalLblP = tpBold(9.5f).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText("CELKEM BEZ DPH", colStarts[5] - 8f, y + 14.5f, totalLblP)
            if (anyPriced) {
                val totalValP = tpBold(9.5f).apply { textAlign = Paint.Align.RIGHT }
                canvas.drawText(fmtKc(baseTotal), right - 4f, y + 14.5f, totalValP)
            }
            y += totalRowH

            canvas.drawRect(left, y, right, y + bottomH, fillWhite)
            canvas.drawLine(left, y + bottomH, right, y + bottomH, strokeThick)
            canvas.drawLine(left, y, left, y + bottomH, strokeThick)
            canvas.drawLine(right, y, right, y + bottomH, strokeThick)
            canvas.drawLine(splitX, y, splitX, y + bottomH, strokeThick)

            drawLayout(canvas, noteLay, left + 6f, y + 5f)
            val handY = y + bottomH - handoverH
            canvas.drawLine(left, handY, splitX, handY, strokeThin)

            val handHalf = leftColW / 2f
            val spz = note.optString("spz", "")
            val prevzal = note.optString("prevzal", "")
            val expedoval = note.optString("expedoval", "")
            val handDate = formatDateCz(note.optString("handoverDate", ""))

            drawLabelValue(canvas, "SPZ: ", spz, left + 6f, handY + 13f, tpRegular(8.8f), tpBold(8.8f))
            drawLabelValue(canvas, "Převzal: ", prevzal, left + handHalf + 4f, handY + 13f, tpRegular(8.8f), tpBold(8.8f))
            drawLabelValue(canvas, "Expedoval: ", expedoval, left + 6f, handY + 29f, tpRegular(8.8f), tpBold(8.8f))
            drawLabelValue(canvas, "Datum předání: ", handDate, left + handHalf + 4f, handY + 29f, tpRegular(8.8f), tpBold(8.8f))

            val sigHalf = rightColW / 2f
            val sigMidX = splitX + sigHalf
            canvas.drawLine(sigMidX, y, sigMidX, y + bottomH, strokeThin)

            canvas.drawText("Podpis dodavatele:", splitX + 6f, y + 12f, tpRegular(8f))
            canvas.drawText("Podpis odběratele:", sigMidX + 6f, y + 12f, tpRegular(8f))

            val includeSup = note.optBoolean("includeSupplierSig", true)
            val supBmp = if (includeSup) decodeDataUrlBitmap(settings.optString("supplierSignature", "")) else null
            val custBmp = decodeDataUrlBitmap(note.optString("signature", ""))

            if (supBmp != null) {
                drawBitmapFit(canvas, supBmp, RectF(splitX + 6f, y + 16f, sigMidX - 6f, y + bottomH - 6f), blackPaint)
                supBmp.recycle()
            }
            if (custBmp != null) {
                drawBitmapFit(canvas, custBmp, RectF(sigMidX + 6f, y + 16f, right - 6f, y + bottomH - 6f), blackPaint)
                custBmp.recycle()
            }

            pdf.finishPage(page)
            FileOutputStream(outFile).use { fos -> pdf.writeTo(fos) }
        } finally {
            pdf.close()
        }
    }

    private fun xmlEsc(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> {
                    val code = ch.code
                    if (code == 0x9 || code == 0xA || code == 0xD || code >= 0x20) sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    private fun makeLayout(text: String, paint: TextPaint, width: Int, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): StaticLayout {
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, width))
            .setAlignment(align).setIncludePad(false).build()
    }

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, x: Float, y: Float) {
        canvas.save(); canvas.translate(x, y); layout.draw(canvas); canvas.restore()
    }

    private fun drawLabelValue(canvas: Canvas, label: String, value: String, x: Float, y: Float, labelPaint: TextPaint, valPaint: TextPaint) {
        canvas.drawText(label, x, y, labelPaint)
        canvas.drawText(value, x + labelPaint.measureText(label), y, valPaint)
    }

    private fun decodeDataUrlBitmap(dataUrl: String?): Bitmap? {
        if (dataUrl.isNullOrBlank()) return null
        return try {
            val base64Part = dataUrl.substringAfter("base64,", dataUrl)
            val bytes = Base64.decode(base64Part, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) { null }
    }

    private fun drawBitmapFit(canvas: Canvas, bmp: Bitmap, box: RectF, paint: Paint) {
        if (bmp.width <= 0 || bmp.height <= 0 || box.width() <= 0 || box.height() <= 0) return
        val scale = min(box.width() / bmp.width.toFloat(), box.height() / bmp.height.toFloat())
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val dx = box.left + (box.width() - dw) / 2f
        val dy = box.top + (box.height() - dh) / 2f
        canvas.drawBitmap(bmp, null, RectF(dx, dy, dx + dw, dy + dh), paint)
    }

    private fun parseOptionalDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        if (raw is Number) return raw.toDouble()
        val s = raw.toString().trim().replace(",", ".")
        return if (s.isEmpty()) null else s.toDoubleOrNull()
    }

    private fun formatDateCz(iso: String): String {
        if (iso.isBlank()) return ""
        val p = iso.split("-")
        return if (p.size == 3) "${p[2].toIntOrNull() ?: p[2]}.${p[1].toIntOrNull() ?: p[1]}.${p[0]}" else iso
    }

    private fun fmtNum(n: Double): String {
        return if (n % 1.0 == 0.0) n.toLong().toString()
        else NumberFormat.getNumberInstance(Locale("cs", "CZ")).apply { maximumFractionDigits = 2 }.format(n)
    }

    private fun fmtKc(n: Double): String {
        val nf = NumberFormat.getNumberInstance(Locale("cs", "CZ")).apply {
            minimumFractionDigits = 2; maximumFractionDigits = 2
        }
        return "${nf.format(n)} Kč"
    }
}
