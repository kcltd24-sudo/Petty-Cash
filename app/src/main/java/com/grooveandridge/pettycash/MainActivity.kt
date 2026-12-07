package com.grooveandridge.pettycash

import android.app.Activity
import android.accounts.Account
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.ByteArrayOutputStream

private data class Entry(
    val id: Long, val date: String, val ticket: String, val description: String,
    val specifications: String, val cashIn: Double, val cashOut: Double,
    val chargedTo: String, val account: String, val receivedBy: String, val approvedBy: String
)

private data class Receipt(val id: Long, val entryId: Long, val uri: String, val name: String)

private class LedgerDb(context: android.content.Context) : SQLiteOpenHelper(context, "petty_cash.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entries (
            id INTEGER PRIMARY KEY AUTOINCREMENT, date TEXT NOT NULL, ticket TEXT NOT NULL,
            description TEXT NOT NULL, specifications TEXT, cash_in REAL NOT NULL DEFAULT 0,
            cash_out REAL NOT NULL DEFAULT 0, charged_to TEXT, account TEXT,
            received_by TEXT, approved_by TEXT)""")
        db.execSQL("CREATE TABLE IF NOT EXISTS opening_balance (id INTEGER PRIMARY KEY CHECK(id=1), amount REAL NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO opening_balance(id,amount) VALUES(1,0)")
        db.execSQL("CREATE TABLE receipts (id INTEGER PRIMARY KEY AUTOINCREMENT, entry_id INTEGER NOT NULL, uri TEXT NOT NULL, name TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("CREATE TABLE IF NOT EXISTS receipts (id INTEGER PRIMARY KEY AUTOINCREMENT, entry_id INTEGER NOT NULL, uri TEXT NOT NULL, name TEXT NOT NULL)")
    }
    fun all(): List<Entry> {
        val result = mutableListOf<Entry>()
        readableDatabase.rawQuery("SELECT * FROM entries ORDER BY date DESC, id DESC", null).use { c ->
            while (c.moveToNext()) result.add(Entry(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4) ?: "", c.getDouble(5), c.getDouble(6), c.getString(7) ?: "", c.getString(8) ?: "", c.getString(9) ?: "", c.getString(10) ?: ""))
        }
        return result
    }
    fun suggestions(column: String): List<String> {
        val allowed = setOf("description", "specifications", "charged_to", "account", "received_by", "approved_by")
        if (column !in allowed) return emptyList()
        val values = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT DISTINCT $column FROM entries WHERE $column IS NOT NULL AND TRIM($column)<>'' ORDER BY $column", null).use { c -> while (c.moveToNext()) values.add(c.getString(0)) }
        return values
    }
    fun nextTicket(date: String): String {
        val parts = date.split("-")
        val year = parts[0].takeLast(2)
        val month = parts[1].toInt()
        val codes = listOf("JA","FE","MR","AP","MY","JN","JL","AU","SE","OC","NO","DE")
        val prefix = year + codes[month - 1]
        var max = 0
        readableDatabase.rawQuery("SELECT ticket FROM entries WHERE ticket LIKE ?", arrayOf("$prefix%" )).use { c ->
            while (c.moveToNext()) { val t = c.getString(0); val n = t.takeLast(3).toIntOrNull() ?: 0; if (n > max) max = n }
        }
        return prefix + String.format(Locale.US, "%03d", max + 1)
    }
    fun openingBalance(): Double = readableDatabase.rawQuery("SELECT amount FROM opening_balance WHERE id=1", null).use { if (it.moveToFirst()) it.getDouble(0) else 0.0 }
    fun setOpeningBalance(amount: Double) { writableDatabase.execSQL("UPDATE opening_balance SET amount=? WHERE id=1", arrayOf(amount)) }
    fun upsert(values: ContentValues, id: Long?): Long {
        return if (id == null) writableDatabase.insert("entries", null, values)
        else { writableDatabase.update("entries", values, "id=?", arrayOf(id.toString())); id }
    }
    fun addReceipt(entryId: Long, uri: String, name: String) {
        val v = ContentValues().apply { put("entry_id", entryId); put("uri", uri); put("name", name) }
        writableDatabase.insert("receipts", null, v)
    }
    fun receipts(entryId: Long): List<Receipt> {
        val result = mutableListOf<Receipt>()
        readableDatabase.rawQuery("SELECT id,entry_id,uri,name FROM receipts WHERE entry_id=? ORDER BY id", arrayOf(entryId.toString())).use { c ->
            while (c.moveToNext()) result.add(Receipt(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3)))
        }
        return result
    }
    // Deleting a transaction intentionally leaves its receipt files untouched.
    fun delete(id: Long) { writableDatabase.delete("entries", "id=?", arrayOf(id.toString())) }
    fun totals(): Triple<Double, Double, Double> {
        var ins=0.0; var outs=0.0
        readableDatabase.rawQuery("SELECT COALESCE(SUM(cash_in),0), COALESCE(SUM(cash_out),0) FROM entries", null).use { if (it.moveToFirst()) { ins=it.getDouble(0); outs=it.getDouble(1) } }
        val opening = readableDatabase.rawQuery("SELECT amount FROM opening_balance WHERE id=1", null).use { if (it.moveToFirst()) it.getDouble(0) else 0.0 }
        return Triple(ins, outs, opening + ins - outs)
    }
}

class MainActivity : Activity() {
    private lateinit var db: LedgerDb
    private lateinit var list: LinearLayout
    private lateinit var summary: TextView
    private val CREATE_XLSX = 7101
    private val PICK_RECEIPTS = 7102
    private val TAKE_RECEIPT_PHOTO = 7103
    private val GOOGLE_SIGN_IN = 7104
    private val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    private var driveStatusView: TextView? = null
    private var driveButton: Button? = null
    private var pendingReceiptUris = mutableListOf<Uri>()
    private var pendingCameraUri: Uri? = null
    private var receiptListView: LinearLayout? = null
    private var activeEntryId: Long? = null
    private var exportMonth = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
    private val money = NumberFormat.getNumberInstance(Locale.US).apply { minimumFractionDigits=2; maximumFractionDigits=2 }
    private fun lkr(v: Double) = "LKR ${money.format(v)}"
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); db=LedgerDb(this); buildScreen() }

    private fun dp(v: Int)= (v*resources.displayMetrics.density).toInt()
    private fun text(s:String, size:Float=14f, color:Int=Color.DKGRAY, bold:Boolean=false): TextView = TextView(this).apply { text=s; textSize=size; setTextColor(color); if(bold) setTypeface(null, android.graphics.Typeface.BOLD) }
    private fun buildScreen() {
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(246,247,251)); setPadding(dp(16),dp(18),dp(16),dp(12)) }
        root.addView(text("GROOVE & RIDGE",12f,Color.GRAY,true))
        root.addView(text("PETTY CASH",25f,Color.rgb(20,30,65),true).apply { setPadding(0,dp(3),0,dp(12)) })
        summary=text("")
        root.addView(summary)
        val actions=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        val add=Button(this).apply { text="＋  Add transaction"; setOnClickListener { showEntryDialog(null) } }
        val opening=Button(this).apply { text="Opening balance"; setOnClickListener { setOpeningBalanceDialog() } }
        actions.addView(add,LinearLayout.LayoutParams(0,dp(52),1.5f)); actions.addView(opening,LinearLayout.LayoutParams(0,dp(52),1f))
        root.addView(actions)
        driveStatusView = text("Google Drive: Not connected", 12f, Color.GRAY)
        driveStatusView!!.setPadding(dp(4), dp(8), dp(4), dp(2))
        root.addView(driveStatusView)
        driveButton = Button(this).apply {
            text = "Connect Google Drive"
            setOnClickListener { connectOrPrepareDrive() }
        }
        root.addView(driveButton)
        updateDriveUi()
        root.addView(text("TRANSACTIONS",13f,Color.GRAY,true).apply { setPadding(0,dp(16),0,dp(8)) })
        val scroll=ScrollView(this)
        list=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root); refresh()
    }
    private fun refresh() {
        val t=db.totals(); summary.text="Deposited   ${lkr(t.first)}\nWithdrawn  ${lkr(t.second)}\nBalance       ${lkr(t.third)}"
        summary.setTextColor(if(t.third<0) Color.rgb(180,35,45) else Color.rgb(20,120,75)); summary.textSize=15f; summary.setTypeface(null,android.graphics.Typeface.BOLD); summary.setPadding(dp(12),dp(12),dp(12),dp(12)); summary.setBackgroundColor(Color.WHITE)
        list.removeAllViews()
        db.all().forEach { e ->
            val card=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(12),dp(10),dp(12),dp(10)); setBackgroundColor(Color.WHITE) }
            val top=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
            val title=TextView(this).apply { text= if(e.ticket=="N/A") "${e.date}  ·  N/A" else "${e.date}  ·  ${e.ticket}"; textSize=13f; setTextColor(Color.rgb(25,35,65)); setTypeface(null,1) }
            top.addView(title,LinearLayout.LayoutParams(0,-2,1f))
            val amount=if(e.cashIn>0) "+ ${lkr(e.cashIn)}" else "− ${lkr(e.cashOut)}"
            top.addView(text(amount,13f,if(e.cashIn>0) Color.rgb(20,130,75) else Color.rgb(180,45,50),true))
            card.addView(top)
            card.addView(text(e.description,15f,Color.DKGRAY,true).apply { setPadding(0,dp(5),0,dp(2)) })
            val meta=listOf(e.chargedTo,e.account,e.specifications).filter { it.isNotBlank() }.joinToString("  ·  ")
            if(meta.isNotBlank()) card.addView(text(meta,12f,Color.GRAY))
            card.setOnClickListener { showEntryDialog(e) }
            card.setOnLongClickListener { AlertDialog.Builder(this).setTitle("Delete transaction?").setMessage("${e.ticket} – ${e.description}").setNegativeButton("Cancel",null).setPositiveButton("Delete") { _,_-> db.delete(e.id); refresh() }.show(); true }
            val lp=LinearLayout.LayoutParams(-1,-2); lp.bottomMargin=dp(8); list.addView(card,lp)
        }
    }



    private fun googleSignInOptions() = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
        .requestEmail()
        .requestScopes(Scope(DRIVE_SCOPE))
        .build()

    private fun updateDriveUi() {
        val account = GoogleSignIn.getLastSignedInAccount(this)
        val connected = account != null && GoogleSignIn.hasPermissions(account, Scope(DRIVE_SCOPE))
        driveStatusView?.text = if (connected) "Google Drive: Connected (${account?.email})" else "Google Drive: Not connected"
        driveStatusView?.setTextColor(if (connected) Color.rgb(20, 125, 75) else Color.GRAY)
        driveButton?.text = if (connected) "Create / Check Petty Cash folders" else "Connect Google Drive"
    }

    private fun connectOrPrepareDrive() {
        val account = GoogleSignIn.getLastSignedInAccount(this)
        if (account == null || !GoogleSignIn.hasPermissions(account, Scope(DRIVE_SCOPE))) {
            val client = GoogleSignIn.getClient(this, googleSignInOptions())
            startActivityForResult(client.signInIntent, GOOGLE_SIGN_IN)
        } else {
            createDriveFolders(account)
        }
    }

    private fun createDriveFolders(account: GoogleSignInAccount) {
        driveButton?.isEnabled = false
        driveStatusView?.text = "Google Drive: Preparing folders..."
        Thread {
            try {
                val email = account.email ?: throw IllegalStateException("The selected Google account has no email address.")
                val token = GoogleAuthUtil.getToken(this, Account(email, "com.google"), "oauth2:$DRIVE_SCOPE")
                val rootId = findOrCreateDriveFolder(token, "Petty Cash", null)
                val year = SimpleDateFormat("yyyy", Locale.US).format(Date())
                val month = SimpleDateFormat("MM-MMMM", Locale.US).format(Date())
                val yearId = findOrCreateDriveFolder(token, year, rootId)
                val monthId = findOrCreateDriveFolder(token, month, yearId)
                getSharedPreferences("drive_settings", MODE_PRIVATE).edit()
                    .putString("root_folder_id", rootId)
                    .putString("year_folder_id", yearId)
                    .putString("month_folder_id", monthId)
                    .putString("account_email", email)
                    .apply()
                runOnUiThread {
                    driveStatusView?.text = "Google Drive connected. Folder ready: Petty Cash / $year / $month"
                    driveStatusView?.setTextColor(Color.rgb(20, 125, 75))
                    driveButton?.text = "Refresh Drive folders"
                    driveButton?.isEnabled = true
                    Toast.makeText(this, "Google Drive connected and folders created.", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    driveStatusView?.text = "Google Drive setup failed: ${e.message ?: "Please try again"}"
                    driveStatusView?.setTextColor(Color.rgb(180, 35, 45))
                    driveButton?.isEnabled = true
                    Toast.makeText(this, "Drive setup failed. Check connection and Google account permissions.", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun driveRequest(token: String, method: String, url: String, body: JSONObject? = null): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val response = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
        connection.disconnect()
        if (code !in 200..299) throw IllegalStateException("Google Drive API error ($code): $response")
        return JSONObject(response)
    }

    private fun findOrCreateDriveFolder(token: String, name: String, parentId: String?): String {
        val safeName = name.replace("\\", "\\\\").replace("'", "\\'")
        val queryParts = mutableListOf(
            "name='$safeName'",
            "mimeType='application/vnd.google-apps.folder'",
            "trashed=false"
        )
        if (parentId != null) queryParts.add("'$parentId' in parents")
        val query = URLEncoder.encode(queryParts.joinToString(" and "), "UTF-8")
        val listUrl = "https://www.googleapis.com/drive/v3/files?q=$query&spaces=drive&fields=files(id,name)&pageSize=100"
        val found = driveRequest(token, "GET", listUrl).optJSONArray("files")
        if (found != null && found.length() > 0) return found.getJSONObject(0).getString("id")
        val body = JSONObject()
            .put("name", name)
            .put("mimeType", "application/vnd.google-apps.folder")
        if (parentId != null) body.put("parents", org.json.JSONArray().put(parentId))
        return driveRequest(token, "POST", "https://www.googleapis.com/drive/v3/files?fields=id,name", body).getString("id")
    }

    private fun chooseExportMonth() {
        val months = db.all().map { it.date.take(7) }.distinct().sortedDescending()
        if (months.isEmpty()) {
            Toast.makeText(this, "Add transactions before exporting.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Export monthly Excel")
            .setItems(months.toTypedArray()) { _, which ->
                exportMonth = months[which]
                val label = monthLabel(exportMonth)
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    putExtra(Intent.EXTRA_TITLE, "Petty_Cash_${label.replace(" ", "_")}.xlsx")
                }
                startActivityForResult(intent, CREATE_XLSX)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun monthLabel(ym: String): String {
        return try { SimpleDateFormat("MMMM_yyyy", Locale.US).format(SimpleDateFormat("yyyy-MM", Locale.US).parse(ym)!!) }
        catch (_: Exception) { ym }
    }

    private fun receiptName(uri: Uri): String {
        var name = "receipt_image"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: name
        }
        return name
    }

    private fun refreshReceiptList() {
        val target = receiptListView ?: return
        target.removeAllViews()
        val all = mutableListOf<Pair<Uri, String>>()
        activeEntryId?.let { id -> db.receipts(id).forEach { all.add(Uri.parse(it.uri) to it.name) } }
        pendingReceiptUris.forEach { all.add(it to receiptName(it)) }
        if (all.isEmpty()) {
            target.addView(text("No receipt images attached yet.", 12f, Color.GRAY))
            return
        }
        all.forEachIndexed { index, item ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val label = TextView(this).apply {
                text = "📎 ${item.second}"
                textSize = 13f
                setTextColor(Color.rgb(35, 75, 140))
                setPadding(0, dp(5), dp(8), dp(5))
                setOnClickListener { openReceipt(item.first) }
            }
            row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            if (index >= all.size - pendingReceiptUris.size) {
                val remove = Button(this).apply {
                    text = "Remove"
                    setOnClickListener {
                        val selectedIndex = index - (all.size - pendingReceiptUris.size)
                        if (selectedIndex in pendingReceiptUris.indices) pendingReceiptUris.removeAt(selectedIndex)
                        refreshReceiptList()
                    }
                }
                row.addView(remove)
            }
            target.addView(row)
        }
    }

    private fun openReceipt(uri: Uri) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No image viewer is available for this receipt.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveReceiptCopy(source: Uri, entryId: Long) {
        try {
            val folder = java.io.File(filesDir, "receipts").apply { mkdirs() }
            val file = java.io.File(folder, "receipt_${System.currentTimeMillis()}_${System.nanoTime()}.jpg")
            contentResolver.openInputStream(source)?.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            val savedUri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            db.addReceipt(entryId, savedUri.toString(), receiptName(source))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not save receipt: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickReceiptImages() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, PICK_RECEIPTS)
    }

    private fun takeReceiptPhoto() {
        try {
            val folder = java.io.File(filesDir, "receipts").apply { mkdirs() }
            val file = java.io.File(folder, "camera_${System.currentTimeMillis()}.jpg")
            pendingCameraUri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(android.provider.MediaStore.EXTRA_OUTPUT, pendingCameraUri)
                clipData = android.content.ClipData.newRawUri("Receipt image", pendingCameraUri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivityForResult(intent, TAKE_RECEIPT_PHOTO)
        } catch (e: Exception) {
            Toast.makeText(this, "Camera could not be opened: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && requestCode == PICK_RECEIPTS && data != null) {
            try {
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        val uri = clip.getItemAt(i).uri
                        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                        pendingReceiptUris.add(uri)
                    }
                } else data.data?.let { uri ->
                    try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                    pendingReceiptUris.add(uri)
                }
                refreshReceiptList()
            } catch (e: Exception) { Toast.makeText(this, "Could not attach image: ${e.message}", Toast.LENGTH_LONG).show() }
        }
        if (requestCode == TAKE_RECEIPT_PHOTO) {
            if (resultCode == RESULT_OK) pendingCameraUri?.let { uri ->
                // Camera image is already stored in the app's private receipts folder.
                val name = "Camera receipt ${System.currentTimeMillis()}.jpg"
                pendingReceiptUris.add(uri)
                refreshReceiptList()
            } else pendingCameraUri = null
        }
        if (requestCode == GOOGLE_SIGN_IN) {
            if (resultCode == RESULT_OK && data != null) {
                try {
                    val account = GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
                    createDriveFolders(account)
                } catch (e: Exception) {
                    driveStatusView?.text = "Google sign-in failed: ${e.message}"
                    driveButton?.isEnabled = true
                }
            } else {
                driveStatusView?.text = "Google Drive: Sign-in cancelled"
                driveButton?.isEnabled = true
            }
            updateDriveUi()
        }
        if (requestCode == CREATE_XLSX && resultCode == RESULT_OK && data?.data != null) {
            try {
                contentResolver.openOutputStream(data.data!!)?.use { out ->
                    out.write(createXlsx(exportMonth))
                }
                Toast.makeText(this, "Monthly Excel workbook saved.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun xmlEscape(v: String): String = v.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")

    private fun createXlsx(ym: String): ByteArray {
        val rows = db.all().filter { it.date.startsWith(ym) }.sortedBy { it.date }
        val monthOpening = db.openingBalance()
        val headers = listOf("Date","Receipt no.","Description","Specifications","Amount deposited","Amount withdrawn","Charged to","Account","Received by","Approved by","Running balance")
        val allRows = mutableListOf<List<String>>()
        allRows.add(listOf("GROOVE AND RIDGE"))
        allRows.add(listOf("PETTY CASH LOG — ${monthLabel(ym).replace("_"," ")}"))
        allRows.add(headers)
        var balance = monthOpening
        allRows.add(listOf(ym+"-01","N/A","Opening Balance","","0.00","0.00","","","","",String.format(Locale.US,"%.2f",balance)))
        rows.forEach { e ->
            balance += e.cashIn - e.cashOut
            allRows.add(listOf(e.date,e.ticket,e.description,e.specifications,
                String.format(Locale.US,"%.2f",e.cashIn),String.format(Locale.US,"%.2f",e.cashOut),
                e.chargedTo,e.account,e.receivedBy,e.approvedBy,String.format(Locale.US,"%.2f",balance)))
        }
        val totalIn=rows.sumOf { it.cashIn }; val totalOut=rows.sumOf { it.cashOut }
        allRows.add(listOf("","","","","","","","","","Total deposited",String.format(Locale.US,"%.2f",totalIn)))
        allRows.add(listOf("","","","","","","","","","Total withdrawn",String.format(Locale.US,"%.2f",totalOut)))
        allRows.add(listOf("","","","","","","","","","Closing balance",String.format(Locale.US,"%.2f",balance)))
        val sheet = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetViews><sheetView workbookViewId="0"><pane ySplit="3" topLeftCell="A4" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><sheetData>""")
        allRows.forEachIndexed { ri, row ->
            sheet.append("<row r=\"${ri+1}\">")
            row.forEachIndexed { ci, value ->
                if (value.isNotEmpty()) {
                    val ref = "${colName(ci+1)}${ri+1}"
                    val numeric = (ri >= 3 && ci in 4..5 || ri >= 3 && ci == 10) && value.toDoubleOrNull()!=null
                    if (numeric) sheet.append("<c r=\"$ref\"><v>$value</v></c>")
                    else sheet.append("<c r=\"$ref\" t=\"inlineStr\"><is><t>${xmlEscape(value)}</t></is></c>")
                }
            }
            sheet.append("</row>")
        }
        sheet.append("</sheetData><autoFilter ref=\"A3:K${3+rows.size}\"/></worksheet>")
        val files = linkedMapOf(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Cash pay" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/worksheets/sheet1.xml" to sheet.toString()
        )
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            files.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
        }
        return output.toByteArray()
    }

    private fun colName(n: Int): String {
        var x=n; val b=StringBuilder()
        while(x>0){ val r=(x-1)%26; b.insert(0,('A'.code+r).toChar()); x=(x-1)/26 }
        return b.toString()
    }

    private fun setOpeningBalanceDialog() {
        val input=EditText(this).apply { inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED; hint="Opening balance (LKR)"; setText(db.openingBalance().toString()) }
        AlertDialog.Builder(this).setTitle("Set opening balance").setMessage("Enter the balance brought forward before transactions in this app.").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save") { _,_->
            val value=input.text.toString().trim().replace(",","").toDoubleOrNull()
            if(value!=null) { db.setOpeningBalance(value); refresh() } else Toast.makeText(this,"Enter a valid amount",Toast.LENGTH_SHORT).show()
        }.show()
    }

    private fun showEntryDialog(existing: Entry?) {
        val wrap=ScrollView(this); val form=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(18),dp(8),dp(18),dp(8)) }; wrap.addView(form)
        fun field(label:String, hint:String="", value:String=""): EditText { form.addView(text(label,12f,Color.GRAY,true).apply { setPadding(0,dp(8),0,dp(3)) }); return EditText(this).apply { this.hint=hint; setText(value); textSize=15f; isSingleLine = true; form.addView(this) } }
        fun auto(label:String, column:String, value:String=""): AutoCompleteTextView { form.addView(text(label,12f,Color.GRAY,true).apply { setPadding(0,dp(8),0,dp(3)) }); return AutoCompleteTextView(this).apply { setText(value); threshold=1; setAdapter(ArrayAdapter(this@MainActivity,android.R.layout.simple_dropdown_item_1line,db.suggestions(column))); textSize=15f; form.addView(this) } }
        var date=existing?.date ?: SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())
        val dateButton=Button(this).apply { text="Date: $date"; setOnClickListener { val c=Calendar.getInstance(); val parts=date.split("-"); c.set(parts[0].toInt(),parts[1].toInt()-1,parts[2].toInt()); DatePickerDialog(this@MainActivity,{_,y,m,d-> date=String.format(Locale.US,"%04d-%02d-%02d",y,m+1,d); text="Date: $date" },c.get(Calendar.YEAR),c.get(Calendar.MONTH),c.get(Calendar.DAY_OF_MONTH)).show() } }
        form.addView(dateButton)
        val type=Spinner(this); type.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,listOf("Cash Out / Payment","Cash In / Receiving")); type.setSelection(if((existing?.cashIn ?: 0.0)>0) 1 else 0); form.addView(text("Transaction type",12f,Color.GRAY,true)); form.addView(type)
        val description=auto("Description","description",existing?.description ?: "")
        val specs=auto("Specifications","specifications",existing?.specifications ?: "")
        val charged=auto("Charged To / Project","charged_to",existing?.chargedTo ?: "")
        val account=auto("Account / Category","account",existing?.account ?: "")
        val received=auto("Received By","received_by",existing?.receivedBy ?: "")
        val approved=auto("Approved By","approved_by",existing?.approvedBy ?: "")
        val cashIn=field("Amount deposited (LKR)","0.00",if((existing?.cashIn ?: 0.0)>0) existing!!.cashIn.toString() else "")
        val cashOut=field("Amount withdrawn (LKR)","0.00",if((existing?.cashOut ?: 0.0)>0) existing!!.cashOut.toString() else "")
        activeEntryId = existing?.id
        pendingReceiptUris = mutableListOf()
        form.addView(text("RECEIPT ATTACHMENTS", 12f, Color.GRAY, true).apply { setPadding(0, dp(12), 0, dp(4)) })
        val receiptActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        receiptActions.addView(Button(this).apply { text = "📷 Camera"; setOnClickListener { takeReceiptPhoto() } }, LinearLayout.LayoutParams(0, dp(48), 1f))
        receiptActions.addView(Button(this).apply { text = "🖼 Gallery"; setOnClickListener { pickReceiptImages() } }, LinearLayout.LayoutParams(0, dp(48), 1f))
        form.addView(receiptActions)
        receiptListView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(receiptListView)
        refreshReceiptList()
        fun number(e:EditText)=e.text.toString().trim().replace(",","").toDoubleOrNull() ?: 0.0
        val dlg=AlertDialog.Builder(this).setTitle(if(existing==null) "New transaction" else "Edit transaction").setView(wrap).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dlg.setOnShowListener { dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val incoming=type.selectedItemPosition==1; val amountIn=if(incoming) number(cashIn) else 0.0; val amountOut=if(incoming) 0.0 else number(cashOut)
            if(description.text.toString().trim().isEmpty()) { description.error="Enter a description"; return@setOnClickListener }
            if((amountIn+amountOut)<=0) { (if(incoming) cashIn else cashOut).error="Enter an amount"; return@setOnClickListener }
            if(amountIn>0 && amountOut>0) { cashOut.error="Use either Cash In or Cash Out"; return@setOnClickListener }
            val ticket=if(incoming) "N/A" else (existing?.ticket?.takeIf { it!="N/A" && existing.date==date } ?: db.nextTicket(date))
            val values=ContentValues().apply { put("date",date); put("ticket",ticket); put("description",description.text.toString().trim()); put("specifications",specs.text.toString().trim()); put("cash_in",amountIn); put("cash_out",amountOut); put("charged_to",charged.text.toString().trim()); put("account",account.text.toString().trim()); put("received_by",received.text.toString().trim()); put("approved_by",approved.text.toString().trim()) }
            val savedId = db.upsert(values,existing?.id)
            pendingReceiptUris.forEach { uri -> saveReceiptCopy(uri, savedId) }
            pendingCameraUri = null
            pendingReceiptUris.clear()
            dlg.dismiss(); refresh()
        } }
        dlg.show()
    }
}
