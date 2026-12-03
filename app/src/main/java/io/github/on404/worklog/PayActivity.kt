package io.github.on404.worklog

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Pay & tax: this month's hours split the Israeli way (regular, extra, overtime, rest day),
 * pay and travel, leave balances, payslips, and the year-end tax refund check with the steps
 * to claim it. Everything stays on the phone; nothing here goes into the report.
 */
class PayActivity : AppCompatActivity() {

    private lateinit var column: LinearLayout
    private lateinit var root: View
    private val lock = AppLock(this)
    private val store get() = PayslipStore(this)
    private val locale get() = appLocale()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) addFrom(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        Look.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pay)
        root = findViewById(R.id.payRoot)
        column = findViewById(R.id.payColumn)
        findViewById<MaterialToolbar>(R.id.payToolbar).setNavigationOnClickListener { finish() }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        val scroll = findViewById<View>(R.id.payScroll)
        val bottom = scroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            root.updatePadding(left = bars.left, top = bars.top, right = bars.right)
            scroll.updatePadding(bottom = bottom + bars.bottom)
            insets
        }
    }

    override fun onStart() {
        super.onStart()
        lock.onStart()
    }

    override fun onResume() {
        super.onResume()
        lock.onResume()
        render()
    }

    override fun onStop() {
        super.onStop()
        lock.onStop()
    }

    private fun money(v: Double) = "₪" + Money.format(Math.round(v).toDouble(), locale)
    private fun money2(v: Double) = "₪" + Money.format(Math.round(v * 100) / 100.0, locale)
    private fun hours(ms: Long) = formatDuration(ms)

    // ---------------- building the page ----------------

    private fun card(title: String): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)) }
        val c = MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewOutlinedStyle).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
            setCardBackgroundColor(Look.color(this@PayActivity, R.attr.wlCard, R.color.card))
            strokeColor = Look.color(this@PayActivity, R.attr.wlCardStroke, R.color.card_stroke)
            radius = dp(20).toFloat()
            addView(box)
        }
        box.addView(TextView(this, null, 0, R.style.WorkLog_SettingsHeader).apply { text = title })
        column.addView(c)
        return box
    }

    private fun line(box: LinearLayout, text: CharSequence, secondary: Boolean = false, accent: Boolean = false, size: Float = 15f): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setPadding(0, dp(3), 0, dp(3))
            setTextColor(
                when {
                    accent -> Look.accent(this@PayActivity)
                    secondary -> ContextCompat.getColor(this@PayActivity, R.color.text_secondary)
                    else -> ContextCompat.getColor(this@PayActivity, R.color.text_primary)
                }
            )
            box.addView(this)
        }

    private fun button(box: LinearLayout, text: String, tonal: Boolean = true, onClick: () -> Unit) =
        MaterialButton(this, null, if (tonal) com.google.android.material.R.attr.materialButtonTonalStyle else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            setOnClickListener { onClick() }
            box.addView(this)
        }

    private fun render() {
        column.removeAllViews()
        val settings = SettingsStore(this).load()
        val profile = SettingsStore(this).profile
        val sessions = WorkStore(this).all()
        val month = YearMonth.now()

        // ---- this month ----
        val b = PayCalc.forMonth(sessions, settings, profile, month)
        val m = card(getString(R.string.pay_this_month, month.month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, locale)))
        line(m, getString(R.string.pay_regular, hours(b.regularMs)))
        if (profile.jobScope < 100 && b.extraMs > 0) line(m, getString(R.string.pay_extra, hours(b.extraMs)))
        if (b.ot125Ms > 0 || b.ot150Ms > 0) line(m, getString(R.string.pay_overtime, hours(b.ot125Ms), hours(b.ot150Ms)))
        if (b.restMs + b.rest175Ms + b.rest200Ms > 0) line(m, getString(R.string.pay_rest, hours(b.restMs + b.rest175Ms + b.rest200Ms)))
        if (profile.jobScope < 100) b.actualScope?.let { line(m, getString(R.string.pay_scope, it, profile.jobScope), secondary = true) }
        if (b.eveningMs > 0 || b.nightMs > 0) line(m, getString(R.string.pay_shift_hours, hours(b.eveningMs), hours(b.nightMs)))
        if (b.nightShifts > 0) line(m, getString(R.string.pay_night_shifts, b.nightShifts), secondary = true, size = 14f)
        if (profile.hasPay && Math.abs(b.shiftExtra) >= 1) line(m, getString(R.string.pay_shift_extra, money(b.shiftExtra)))
        if (profile.monthly && profile.monthlySalary > 0) {
            line(m, getString(R.string.pay_hour_value, money2(profile.hourValue), Money.plain(profile.fullMonthHours * profile.jobScope / 100.0, locale)), secondary = true, size = 14f)
            if (b.overtimeValue >= 1) line(m, getString(R.string.pay_overtime_value, money(b.overtimeValue)))
            if (profile.globalOvertime > 0) {
                line(m, getString(R.string.global_covers, money(profile.globalOvertime), Money.plain(Math.round(b.globalHours * 10) / 10.0, locale), hours(b.overtimeMs)))
                if (b.globalShortfall >= 1) line(m, getString(R.string.global_short_long, money(b.globalShortfall)), accent = true)
                else line(m, getString(R.string.global_ok), secondary = true, size = 14f)
            }
        }
        if (profile.hasPay) line(m, getString(R.string.pay_estimate, money(b.pay)), accent = true, size = 17f)
        if (profile.travelFare > 0) line(m, getString(R.string.pay_travel, b.workDays, money(PayCalc.travel(b, profile))))
        Leave.balance(settings, profile)?.let { l ->
            line(m, getString(R.string.leave_line, Money.plain(Math.round(l.vacation * 10) / 10.0, locale), Money.plain(Math.round(l.sick * 10) / 10.0, locale)))
        }
        line(m, getString(R.string.pay_rules_hint, Money.plain(profile.fullWeekHours, locale), Money.plain(profile.dayLimitHours, locale)), secondary = true, size = 13f)

        // ---- payslips ----
        val slips = store.all().sortedWith(compareByDescending<Payslip> { it.year }.thenByDescending { it.month })
        val p = card(getString(R.string.payslips_title))
        if (slips.isEmpty()) line(p, getString(R.string.payslips_empty), secondary = true)
        slips.take(36).forEach { s ->
            line(p, getString(R.string.payslip_row, "%02d/%d".format(s.month, s.year), s.employer.ifBlank { "—" }, money(s.gross), money(s.tax))).apply {
                setPadding(0, dp(8), 0, dp(8))
                minHeight = dp(44)
                setOnClickListener { edit(s, null) }
            }
        }
        button(p, getString(R.string.payslip_add)) {
            try {
                picker.launch(arrayOf("application/pdf", "image/*"))
            } catch (e: ActivityNotFoundException) {
                edit(Payslip(0, LocalDate.now().year, LocalDate.now().monthValue, "", 0.0, 0.0), null)
            }
        }
        button(p, getString(R.string.payslip_add_by_hand), tonal = false) {
            val prev = YearMonth.now().minusMonths(1)
            edit(Payslip(0, prev.year, prev.monthValue, slips.firstOrNull()?.employer ?: SettingsStore(this).profile.employer, 0.0, 0.0), null)
        }

        // ---- tax refund check, newest year first ----
        val today = LocalDate.now()
        slips.map { it.year }.distinct().sortedDescending().forEach { year ->
            val c = store.check(year, today) ?: return@forEach
            val t = card(getString(R.string.tax_title, year))
            line(t, getString(R.string.tax_months, c.months, c.employers))
            line(t, getString(R.string.tax_gross, money(c.gross)))
            line(t, getString(R.string.tax_withheld, money(c.withheld)))
            line(t, getString(R.string.tax_due, money(c.due), Money.plain(c.info.points, locale)))
            when {
                !IsraelTax.knows(year) -> line(t, getString(R.string.tax_unknown_year), secondary = true)
                !c.finished -> line(t, getString(R.string.tax_in_progress, money(c.refund)), accent = true)
                c.refund >= 100 -> line(t, getString(R.string.tax_refund, money(c.refund)), accent = true, size = 18f)
                c.refund <= -100 -> line(t, getString(R.string.tax_owe, money(-c.refund)), secondary = true)
                else -> line(t, getString(R.string.tax_even), secondary = true)
            }
            if (c.partYear) line(t, getString(R.string.tax_reason_part_year, c.months), size = 14f)
            if (c.twoEmployers) line(t, getString(R.string.tax_reason_two_employers), size = 14f)
            if (c.missingPoints) line(t, getString(R.string.tax_reason_points, Money.plain(c.pointsOnSlips, locale), Money.plain(c.info.points, locale)), size = 14f)
            if (c.info.donations >= IsraelTax.DONATION_MIN) line(t, getString(R.string.tax_reason_donations, money(c.info.donations * IsraelTax.DONATION_CREDIT)), size = 14f)
            if (c.finished) {
                val deadline = IsraelTax.deadline(year)
                val text = getString(R.string.tax_deadline, deadline.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)))
                line(t, text, secondary = deadline.year != today.year, accent = deadline.year == today.year, size = 13f)
            }
            button(t, getString(R.string.tax_my_details)) { editYear(year) }
        }

        // ---- how to claim ----
        val h = card(getString(R.string.tax_how_title))
        line(h, getString(R.string.tax_how_short), secondary = true, size = 14f)
        button(h, getString(R.string.tax_steps)) { showSteps() }
        line(h, getString(R.string.tax_disclaimer), secondary = true, size = 12f)
    }

    // ---------------- payslips ----------------

    /** Copies the chosen file into the app's private folder, reads what it can, and opens it for checking. */
    private fun addFrom(uri: Uri) {
        val type = contentResolver.getType(uri) ?: ""
        val ext = when {
            type.contains("pdf") -> "pdf"
            type.contains("png") -> "png"
            type.startsWith("image/") -> "jpg"
            else -> return snack(getString(R.string.payslip_bad_file))
        }
        val name = "slip_${System.currentTimeMillis()}.$ext"
        val target = File(store.folder, name)
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE) throw IllegalStateException("too big")
                        out.write(buf, 0, n)
                    }
                }
            } ?: throw IllegalStateException("no file")
        } catch (e: Exception) {
            target.delete()
            return snack(getString(R.string.payslip_bad_file))
        }
        val prev = YearMonth.now().minusMonths(1)
        val blank = Payslip(0, prev.year, prev.monthValue, store.all().maxByOrNull { it.id }?.employer ?: SettingsStore(this).profile.employer, 0.0, 0.0, file = name)
        if (ext == "pdf") openPdf(target, blank, null) else edit(blank, PayslipReader.Found())
    }

    /** Opens a PDF: a picture of page 1 and (Android 15+) its text. Asks for the password when it has one. */
    private fun openPdf(file: File, slip: Payslip, password: String?) {
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                val renderer = if (password != null && Build.VERSION.SDK_INT >= 35) open35(fd, password) else PdfRenderer(fd)
                renderer.use { r ->
                    val text = if (Build.VERSION.SDK_INT >= 35 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13) pageText(r) else ""
                    edit(slip, if (text.isNotBlank()) PayslipReader.read(text) else PayslipReader.Found())
                }
            }
        } catch (e: SecurityException) {
            // payslips are often sent with a password (usually the ID number)
            if (Build.VERSION.SDK_INT >= 35) askPdfPassword(file, slip, wrong = password != null)
            else {
                snack(getString(R.string.payslip_locked_old))
                edit(slip, PayslipReader.Found())
            }
        } catch (e: Exception) {
            edit(slip, PayslipReader.Found())
        }
    }

    @RequiresApi(35)
    private fun open35(fd: ParcelFileDescriptor, password: String) =
        PdfRenderer(fd, android.graphics.pdf.LoadParams.Builder().setPassword(password).build())

    @RequiresApi(35)
    private fun pageText(r: PdfRenderer): String = (0 until minOf(r.pageCount, 2)).joinToString("\n") { i ->
        r.openPage(i).use { page -> page.textContents.joinToString("\n") { it.text } }
    }

    private fun askPdfPassword(file: File, slip: Payslip, wrong: Boolean) {
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.payslip_password_title)
            .setMessage(if (wrong) R.string.payslip_password_wrong else R.string.payslip_password_msg)
            .setView(LinearLayout(this).apply { setPadding(dp(24), 0, dp(24), 0); addView(input) })
            .setPositiveButton(R.string.payslip_open) { _, _ -> openPdf(file, slip, input.text.toString()) }
            .setNegativeButton(R.string.payslip_by_hand) { _, _ -> edit(slip, PayslipReader.Found()) }
            .show()
    }

    private fun preview(file: File, password: String? = null): Bitmap? = try {
        if (file.name.endsWith(".pdf")) {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    r.openPage(0).use { page ->
                        val w = 1000
                        val h = (w.toFloat() * page.height / page.width).toInt().coerceIn(1, 3000)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(Color.WHITE)
                            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            var sample = 1
            while (o.outWidth / sample > 1600) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (e: Exception) {
        null
    }

    private fun num(e: EditText) = e.text.toString().replace(",", "").trim().toDoubleOrNull()

    /** The payslip's numbers, to check or type in. [found] = what was read from the file (null: an existing payslip). */
    private fun edit(slip: Payslip, found: PayslipReader.Found?) {
        val v = layoutInflater.inflate(R.layout.dialog_payslip, null)
        val monthIn = v.findViewById<EditText>(R.id.slipMonth)
        val yearIn = v.findViewById<EditText>(R.id.slipYear)
        val employerIn = v.findViewById<EditText>(R.id.slipEmployer)
        val grossIn = v.findViewById<EditText>(R.id.slipGross)
        val taxIn = v.findViewById<EditText>(R.id.slipTax)
        val pointsIn = v.findViewById<EditText>(R.id.slipPoints)
        val f = found ?: PayslipReader.Found()
        monthIn.setText((f.month ?: slip.month).toString())
        yearIn.setText((f.year ?: slip.year).toString())
        employerIn.setText(slip.employer)
        (f.gross ?: slip.gross.takeIf { it > 0 })?.let { grossIn.setText(plain(it)) }
        (f.tax ?: slip.tax.takeIf { slip.id != 0L })?.let { taxIn.setText(plain(it)) }
        (f.points ?: slip.points.takeIf { it > 0 })?.let { pointsIn.setText(plain(it)) }
        val got = listOfNotNull(f.gross, f.tax, f.points).size
        v.findViewById<TextView>(R.id.slipFound).text = when {
            found == null -> ""
            got > 0 -> getString(R.string.payslip_found)
            slip.file.endsWith(".pdf") -> getString(R.string.payslip_not_found_pdf)
            else -> getString(R.string.payslip_type_it)
        }
        if (slip.file.isNotEmpty()) preview(File(store.folder, slip.file))?.let {
            v.findViewById<ImageView>(R.id.slipPreview).apply { setImageBitmap(it); visibility = View.VISIBLE }
        }
        val b = MaterialAlertDialogBuilder(this)
            .setTitle(if (slip.id == 0L) R.string.payslip_add else R.string.payslip_edit)
            .setView(v)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel) { _, _ -> if (slip.id == 0L && slip.file.isNotEmpty()) File(store.folder, slip.file).delete() }
        if (slip.id != 0L) b.setNeutralButton(R.string.delete) { _, _ ->
            store.remove(slip.id)
            render()
            snack(getString(R.string.payslip_deleted))
        }
        val d = b.create()
        d.setOnShowListener {
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val month = monthIn.text.toString().toIntOrNull()
                val year = yearIn.text.toString().toIntOrNull()
                val gross = num(grossIn)
                val tax = num(taxIn) ?: 0.0
                val points = num(pointsIn) ?: 0.0
                when {
                    month !in 1..12 -> monthIn.error = getString(R.string.payslip_bad_month)
                    year !in 2000..2100 -> yearIn.error = getString(R.string.payslip_bad_year)
                    gross == null || gross < 0 || gross > 10_000_000 -> grossIn.error = getString(R.string.payslip_bad_amount)
                    tax < 0 || tax > gross -> taxIn.error = getString(R.string.payslip_bad_tax)
                    points !in 0.0..30.0 -> pointsIn.error = getString(R.string.payslip_bad_amount)
                    else -> {
                        store.put(slip.copy(year = year!!, month = month!!, employer = employerIn.text.toString().trim().take(60),
                            gross = gross, tax = tax, points = points))
                        d.dismiss()
                        render()
                        snack(getString(R.string.payslip_saved))
                    }
                }
            }
        }
        d.show()
    }

    private fun plain(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else "%.2f".format(java.util.Locale.US, d)

    /** The user's credit points and donations for a year. */
    private fun editYear(year: Int) {
        val y = store.year(year)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(4), dp(24), 0) }
        box.addView(TextView(this).apply {
            text = getString(R.string.tax_points_help)
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@PayActivity, R.color.text_secondary))
        })
        val points = EditText(this).apply {
            hint = getString(R.string.tax_points); setText(plain(y.points))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val donations = EditText(this).apply {
            hint = getString(R.string.tax_donations); if (y.donations > 0) setText(plain(y.donations))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(TextView(this).apply { text = getString(R.string.tax_points); setPadding(0, dp(10), 0, 0) })
        box.addView(points)
        box.addView(TextView(this).apply { text = getString(R.string.tax_donations); setPadding(0, dp(10), 0, 0) })
        box.addView(donations)
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.tax_my_details_year, year))
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton(R.string.save) { _, _ ->
                val p = points.text.toString().toDoubleOrNull()?.takeIf { it in 0.0..30.0 } ?: y.points
                val dn = donations.text.toString().replace(",", "").toDoubleOrNull()?.takeIf { it in 0.0..10_000_000.0 } ?: 0.0
                store.putYear(TaxYear(year, p, dn))
                render()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showSteps() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tax_steps)
            .setMessage(R.string.tax_steps_text)
            .setPositiveButton(R.string.tax_open_form) { _, _ ->
                val he = locale.language == "iw" || locale.language == "he"
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(if (he) FORM_135_HE else FORM_135_EN)))
                } catch (e: ActivityNotFoundException) {
                    snack(getString(R.string.no_browser))
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun snack(msg: String) = Snackbar.make(root, msg, Snackbar.LENGTH_LONG).show()

    companion object {
        private const val MAX_FILE = 15L * 1024 * 1024
        const val FORM_135_HE = "https://www.gov.il/he/service/itc135"
        const val FORM_135_EN = "https://www.gov.il/en/service/itc135"
    }
}
