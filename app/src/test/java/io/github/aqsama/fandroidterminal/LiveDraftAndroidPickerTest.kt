// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.net.Uri
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveDraftAndroidPickerTest {
    private val ourDocuments = "io.example.fandroidterminal.documents"

    @Test fun rejectsGuestProviderIncludingUserQualifiedAuthorityAndOtherSchemes() {
        for (uri in listOf(
            "content://$ourDocuments/document/example",
            "content://10@$ourDocuments/document/example",
            "content://${ourDocuments.uppercase()}/document/example",
            "content:/document/example",
            "file:///sdcard/Download/draft.txt",
            "https://downloads.example/document/example",
        )) assertFalse(uri, isDraftCopyDestination(Uri.parse(uri), ourDocuments))
        assertTrue(isDraftCopyDestination(Uri.parse("content://com.android.providers.downloads.documents/document/123"), ourDocuments))
    }
}
