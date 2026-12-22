/*
 * nc fork: PDF viewer. SPDX-License-Identifier: GPL-3.0-or-later
 */

package me.zhanghai.android.files.nc.pdf

import me.zhanghai.android.files.BuildConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class AndroidXPdfTest {
    @Test
    fun upstreamStateMatchesDependency() {
        val file = listOf("../docs", "docs").map { File(it, "androidx-pdf/UPSTREAM_STATE.json") }
            .first { it.exists() }
        val json = JSONObject(file.readText())
        assertEquals(BuildConfig.NC_ANDROIDX_PDF_VERSION, json.getString("syncedVersion"))
    }
}
