package io.github.on404.worklog

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min

/**
 * Israeli income tax for one year of salary, to estimate a refund (Form 135). An estimate only:
 * it knows the tax brackets and the credit point value of 2020–2026; the user gives their credit points
 * and donations. Salary only (no other income).
 */
object IsraelTax {
    /** Upper limits (annual ₪) of the 10%, 14%, 20%, 31%, 35% and 47% brackets; above the last: +3% surtax. */
    private val brackets = mapOf(
        2020 to longArrayOf(75_960, 108_960, 174_960, 243_120, 505_920, 651_600),
        2021 to longArrayOf(75_480, 108_360, 173_880, 241_680, 502_920, 647_640),
        2022 to longArrayOf(77_400, 110_880, 178_080, 247_440, 514_920, 663_240),
        2023 to longArrayOf(81_480, 116_760, 187_440, 260_520, 542_160, 698_280),
        2024 to longArrayOf(84_120, 120_720, 193_800, 269_280, 560_280, 721_560),
        2025 to longArrayOf(84_120, 120_720, 193_800, 269_280, 560_280, 721_560),
        2026 to longArrayOf(84_120, 120_720, 228_000, 301_200, 560_280, 721_560)
    )
    private val rates = doubleArrayOf(0.10, 0.14, 0.20, 0.31, 0.35, 0.47)
    /** One credit point a year. */
    private val pointValue = mapOf(2020 to 2628, 2021 to 2616, 2022 to 2676, 2023 to 2820, 2024 to 2904, 2025 to 2904, 2026 to 2904)

    const val DONATION_CREDIT = 0.35
    /** Donations count only above a small yearly minimum (about 200 ₪). */
    const val DONATION_MIN = 200.0
    /** A refund can be asked for up to 6 years after the tax year ends. */
    const val YEARS_BACK = 6

    val years: IntRange get() = brackets.keys.min()..brackets.keys.max()
    fun knows(year: Int) = year in brackets
    fun pointValue(year: Int): Int = pointValue[year] ?: pointValue.getValue(brackets.keys.max())

    /** Tax before credits on a year's taxable salary. */
    fun grossTax(year: Int, income: Double): Double {
        val limits = brackets[year] ?: brackets.getValue(brackets.keys.max())
        var tax = 0.0
        var lower = 0.0
        for (i in limits.indices) {
            val upper = limits[i].toDouble()
            if (income > lower) tax += (min(income, upper) - lower) * rates[i]
            lower = upper
        }
        if (income > lower) tax += (income - lower) * (rates.last() + 0.03)
        return tax
    }

    /** The year's tax after credit points and donations (never below 0). */
    fun tax(year: Int, income: Double, points: Double, donations: Double): Double {
        val donationCredit = if (donations >= DONATION_MIN) min(donations, income * 0.3) * DONATION_CREDIT else 0.0
        return max(0.0, grossTax(year, income) - points * pointValue(year) - donationCredit)
    }

    /** The last day a refund for [year] can be asked for. */
    fun deadline(year: Int): LocalDate = LocalDate.of(year + YEARS_BACK, 12, 31)
}

/** One month's payslip: the numbers a refund check needs (and the picture of it, kept on the phone). */
data class Payslip(
    val id: Long,
    val year: Int,
    val month: Int,
    val employer: String,
    /** Taxable salary this month (ברוטו למס). */
    val gross: Double,
    /** Income tax withheld this month. */
    val tax: Double,
    /** Credit points the employer used (0 = not shown). */
    val points: Double = 0.0,
    /** The saved file ("" = none): a name inside the app's private payslips folder. */
    val file: String = ""
)

/** What the user says about a tax year: their credit points and donations. */
data class TaxYear(val year: Int, val points: Double = 2.25, val donations: Double = 0.0)

/** A year's refund estimate and the reasons a refund is likely. */
data class RefundCheck(
    val year: Int,
    val months: Int,
    val employers: Int,
    val gross: Double,
    val withheld: Double,
    val due: Double,
    val pointsOnSlips: Double,
    val info: TaxYear,
    val finished: Boolean
) {
    val refund get() = withheld - due
    val partYear get() = finished && months in 1..11
    val twoEmployers get() = employers > 1
    val missingPoints get() = pointsOnSlips > 0 && info.points - pointsOnSlips >= 0.25
}

/** Payslips and tax-year answers, in the app's private storage (files/payslips.json + files/payslips/). */
class PayslipStore(context: Context) {
    private val c = context.applicationContext
    private val file = AtomicFile(File(c.filesDir, FILE))
    val folder: File get() = File(c.filesDir, "payslips").apply { mkdirs() }

    fun all(): List<Payslip> = load().first
    fun years(): Map<Int, TaxYear> = load().second

    private fun load(): Pair<List<Payslip>, Map<Int, TaxYear>> {
        val text = try { String(file.readFully(), Charsets.UTF_8) } catch (e: Exception) { return emptyList<Payslip>() to emptyMap() }
        return try { parse(JSONObject(text)) } catch (e: Exception) { emptyList<Payslip>() to emptyMap() }
    }

    private fun write(slips: List<Payslip>, years: Map<Int, TaxYear>) {
        val out = file.startWrite()
        try {
            out.write(toJson(slips, years).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    fun put(p: Payslip): Payslip {
        val (slips, years) = load()
        val id = if (p.id == 0L) (slips.maxOfOrNull { it.id } ?: 0L) + 1 else p.id
        val saved = p.copy(id = id)
        write(slips.filterNot { it.id == id } + saved, years)
        return saved
    }

    fun remove(id: Long) {
        val (slips, years) = load()
        slips.firstOrNull { it.id == id }?.file?.takeIf { it.isNotEmpty() }?.let { File(folder, it).delete() }
        write(slips.filterNot { it.id == id }, years)
    }

    fun putYear(y: TaxYear) {
        val (slips, years) = load()
        write(slips, years + (y.year to y))
    }

    fun replaceAll(slips: List<Payslip>, years: Map<Int, TaxYear>) = write(slips, years)

    fun year(year: Int): TaxYear = years()[year] ?: TaxYear(year)

    fun check(year: Int, today: LocalDate = LocalDate.now()): RefundCheck? {
        val slips = all().filter { it.year == year }
        if (slips.isEmpty()) return null
        val info = year(year)
        val gross = slips.sumOf { it.gross }
        return RefundCheck(
            year = year,
            months = slips.map { it.month }.distinct().size,
            employers = slips.map { it.employer.trim().lowercase() }.distinct().size,
            gross = gross,
            withheld = slips.sumOf { it.tax },
            due = IsraelTax.tax(year, gross, info.points, info.donations),
            pointsOnSlips = slips.map { it.points }.filter { it > 0 }.maxOrNull() ?: 0.0,
            info = info,
            finished = year < today.year
        )
    }

    companion object {
        const val FILE = "payslips.json"
        const val MAX = 400

        fun toJson(slips: List<Payslip>, years: Map<Int, TaxYear>): JSONObject = JSONObject().apply {
            put("payslips", JSONArray().apply {
                slips.forEach { p ->
                    put(JSONObject().apply {
                        put("id", p.id); put("year", p.year); put("month", p.month); put("employer", p.employer)
                        put("gross", p.gross); put("tax", p.tax); put("points", p.points); put("file", p.file)
                    })
                }
            })
            put("taxYears", JSONArray().apply {
                years.values.forEach { y -> put(JSONObject().apply { put("year", y.year); put("points", y.points); put("donations", y.donations) }) }
            })
        }

        /** Reads and checks the numbers (bad entries are left out). */
        fun parse(o: JSONObject): Pair<List<Payslip>, Map<Int, TaxYear>> {
            val slips = mutableListOf<Payslip>()
            val a = o.optJSONArray("payslips") ?: JSONArray()
            for (i in 0 until min(a.length(), MAX)) {
                val p = a.optJSONObject(i) ?: continue
                val year = p.optInt("year"); val month = p.optInt("month")
                val gross = p.optDouble("gross", -1.0); val tax = p.optDouble("tax", -1.0)
                if (year !in 2000..2100 || month !in 1..12 || gross !in 0.0..10_000_000.0 || tax !in 0.0..gross.coerceAtLeast(0.0)) continue
                val file = p.optString("file", "").takeIf { it.matches(Regex("[A-Za-z0-9_.-]{0,60}")) && !it.contains("..") } ?: ""
                slips += Payslip(p.optLong("id", (i + 1).toLong()), year, month, p.optString("employer", "").take(60),
                    gross, tax, p.optDouble("points", 0.0).coerceIn(0.0, 30.0), file)
            }
            val years = mutableMapOf<Int, TaxYear>()
            val y = o.optJSONArray("taxYears") ?: JSONArray()
            for (i in 0 until min(y.length(), 50)) {
                val t = y.optJSONObject(i) ?: continue
                val year = t.optInt("year")
                if (year !in 2000..2100) continue
                years[year] = TaxYear(year, t.optDouble("points", 2.25).coerceIn(0.0, 30.0), t.optDouble("donations", 0.0).coerceIn(0.0, 10_000_000.0))
            }
            return slips to years
        }
    }
}

/**
 * Reads a payslip's text (from a PDF that has text) and finds the month, the taxable salary,
 * the income tax and the credit points. Best effort: the user always checks the numbers.
 */
object PayslipReader {
    data class Found(val year: Int? = null, val month: Int? = null, val gross: Double? = null, val tax: Double? = null, val points: Double? = null)

    private val number = Regex("""\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?""")
    private val monthYear = Regex("""\b(0?[1-9]|1[0-2])\s*[/.\-]\s*(20\d{2})\b""")

    private fun numbers(line: String) = number.findAll(line).mapNotNull { it.value.replace(",", "").toDoubleOrNull() }.toList()

    fun read(text: String): Found {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val my = lines.firstNotNullOfOrNull { l -> if (l.contains("חודש") || l.contains("תלוש") || l.contains("Month", true)) monthYear.find(l) else null }
            ?: monthYear.find(text)
        fun amountAfter(labels: List<String>, exclude: List<String> = emptyList(), pick: (List<Double>) -> Double?): Double? =
            lines.firstNotNullOfOrNull { l ->
                if (labels.any { l.contains(it, ignoreCase = true) } && exclude.none { l.contains(it, ignoreCase = true) })
                    pick(numbers(l).filter { it >= 1 && it < 10_000_000 }) else null
            }
        val gross = amountAfter(listOf("ברוטו למס", "חייב במס", "הכנסה חייבת", "שכר למס", "Taxable"), pick = { it.maxOrNull() })
            ?: amountAfter(listOf("סה\"כ ברוטו", "סה״כ ברוטו", "שכר ברוטו", "ברוטו", "Gross"), pick = { it.maxOrNull() })
        val tax = amountAfter(listOf("מס הכנסה", "Income tax"), exclude = listOf("ברוטו", "חייב", "Gross", "נקודות"), pick = { it.firstOrNull() })
        val points = lines.firstNotNullOfOrNull { l ->
            if (l.contains("נקודות זיכוי") || l.contains("נק' זיכוי") || l.contains("Credit points", true))
                numbers(l).firstOrNull { it in 0.25..20.0 && (it * 4) % 1.0 < 0.01 } else null
        }
        return Found(my?.groupValues?.get(2)?.toInt(), my?.groupValues?.get(1)?.toInt(), gross, tax?.takeIf { gross == null || it < gross }, points)
    }
}
