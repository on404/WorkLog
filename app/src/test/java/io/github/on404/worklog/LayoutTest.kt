package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A page can have a second layout (sideways). The code looks for the same views in both,
 * so a view that is missing from one of them would crash the app only when the phone is turned.
 */
class LayoutTest {
    private val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
    private val id = Regex("""android:id="@\+id/([A-Za-z0-9_]+)"""")
    private fun ids(f: File) = id.findAll(f.readText()).map { it.groupValues[1] }.toSet()

    @Test fun everyLayoutVariant_hasTheSameViews() {
        val variants = res.listFiles()!!.filter { it.isDirectory && it.name.startsWith("layout-") }
        assertTrue(variants.any { it.name == "layout-land" })
        for (dir in variants) for (f in dir.listFiles()!!) {
            val main = File(res, "layout/${f.name}")
            assertTrue("${f.name} exists only in ${dir.name}", main.exists())
            assertEquals("views missing from ${dir.name}/${f.name}", emptySet<String>(), ids(main) - ids(f))
        }
    }
}
