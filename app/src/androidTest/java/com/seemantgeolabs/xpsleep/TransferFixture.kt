package com.seemantgeolabs.xpsleep

import android.net.Uri
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import com.seemantgeolabs.xpsleep.core.at
import com.seemantgeolabs.xpsleep.core.newId
import org.junit.After
import org.junit.Before
import java.io.File
import java.time.LocalDate

abstract class TransferFixture : TrackingFixture() {
    protected val morning = LocalDate.now().minusDays(66).at(350)
    protected val model get() = ViewModelProvider(ui.activity)[SleepModel::class.java]
    protected val folder by lazy { File(context.cacheDir, "transfer-${newId()}").apply { mkdirs() } }

    @Before fun openPage() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Your data")
        waitFor("Save backup")
    }

    @After fun closePage() {
        try {
            ui.runOnIdle { model.cancelImport() }
        } finally { folder.deleteRecursively() }
    }

    protected fun document(name: String) = Uri.fromFile(File(folder, name))

    protected fun perform(action: SleepModel.() -> Unit) {
        val vm = ui.runOnIdle { model.also { it.action() } }
        ui.waitUntil(30_000) { vm.operation == null }
        ui.waitForIdle()
    }
}
