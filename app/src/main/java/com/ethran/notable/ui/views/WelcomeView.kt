package com.ethran.notable.ui.views

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.font.FontFamily
import com.ethran.notable.ui.components.TextAction
import com.ethran.notable.ui.components.RowRule
import com.ethran.notable.ui.theme.Kaleido
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ethran.notable.PACKAGE_NAME
import com.ethran.notable.R
import com.ethran.notable.editor.utils.getCurRefreshModeString
import com.ethran.notable.editor.utils.isRecommendedRefreshMode
import com.ethran.notable.editor.utils.setRecommendedMode
import com.ethran.notable.navigation.NavigationDestination
import com.ethran.notable.ui.viewmodels.WelcomeViewModel
import com.ethran.notable.utils.hasUsableStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch


object WelcomeDestination : NavigationDestination {
    override val route = "welcome"
}

@Composable
fun WelcomeView(
    goToLibrary: () -> Unit = {},
    viewModel: WelcomeViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var filePermissionGranted by remember { mutableStateOf(hasUsableStorage(context)) }
    var recommendedRefreshMode by remember { mutableStateOf(isRecommendedRefreshMode()) }
    var refreshModeString by remember { mutableStateOf(getCurRefreshModeString()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                filePermissionGranted = hasUsableStorage(context)
                recommendedRefreshMode = isRecommendedRefreshMode()
                refreshModeString = getCurRefreshModeString()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    @RequiresApi(Build.VERSION_CODES.R)
    fun requestManageAllFilesPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
        intent.data = Uri.fromParts("package", PACKAGE_NAME, null)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
    }

    fun requestPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    context as Activity,
                    arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    1001
                )
            }
        } else if (!Environment.isExternalStorageManager()) {
            requestManageAllFilesPermission()
        }
    }


    // Call the stateless content view
    WelcomeContent(
        filePermissionGranted = filePermissionGranted,
        recommendedRefreshMode = recommendedRefreshMode,
        refreshModeString = refreshModeString,
        onFilePermissionRequest = { requestPermissions() },
        onRefreshModeRequest = {
            setRecommendedMode()
            recommendedRefreshMode = isRecommendedRefreshMode()
            refreshModeString = getCurRefreshModeString()
        },
        onContinue = {
            viewModel.removeWelcome()
            goToLibrary()
        }
    )
}

@Composable
fun WelcomeContent(
    filePermissionGranted: Boolean,
    recommendedRefreshMode: Boolean,
    refreshModeString: String,
    onFilePermissionRequest: () -> Unit,
    onRefreshModeRequest: () -> Unit,
    onContinue: () -> Unit
) {
    Surface(modifier = Modifier.fillMaxSize(), color = Kaleido.Paper) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // The controls and instructions must remain reachable with large type
            // and in landscape. Only the action to continue stays docked.
            Column(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.welcome_view_title), color = Kaleido.Ink,
                    fontSize = 30.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.welcome_view_subtitle), fontSize = 16.sp, color = Kaleido.Muted)
                RowRule()
                PermissionItem(
                    title = stringResource(R.string.welcome_view_file_access),
                    description = stringResource(R.string.welcome_view_file_access_explanation),
                    isGranted = filePermissionGranted,
                    buttonText = stringResource(if (filePermissionGranted) R.string.welcome_view_permissions_granted
                        else R.string.welcome_view_permissions_button),
                    onClick = onFilePermissionRequest,
                )
                RowRule()
                PermissionItem(
                    title = stringResource(R.string.welcome_view_refresh_mode),
                    description = stringResource(R.string.welcome_view_refresh_mode_details),
                    isGranted = recommendedRefreshMode,
                    buttonText = stringResource(if (recommendedRefreshMode) R.string.welcome_view_refresh_mode_applied
                        else R.string.welcome_view_refresh_mode_set_hd_mode, refreshModeString),
                    onClick = onRefreshModeRequest,
                )
                RowRule()
                OnyxUnfreezeInstruction()
                ShowInstructions()
            }
            TextAction(
                label = stringResource(if (filePermissionGranted) R.string.welcome_view_continue
                    else R.string.welcome_view_complete_setup_first),
                onClick = onContinue, enabled = filePermissionGranted, filled = filePermissionGranted,
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 12.dp),
            )
        }
    }
}

@Composable
fun OnyxUnfreezeInstruction() {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.welcome_view_prevent_frozen), color = Kaleido.Ink,
            fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(stringResource(R.string.welcome_view_prevent_frozen_details), color = Kaleido.Ink, fontSize = 15.sp)
        Text(stringResource(R.string.welcome_view_prevent_frozen_instructions), color = Kaleido.Ink,
            fontSize = 15.sp, lineHeight = 22.sp)
    }
}

@Composable
fun ShowInstructions() {
    RowRule()
    var showTips by rememberSaveable { mutableStateOf(false) }
    TextAction(
        stringResource(R.string.welcome_view_quick_start_title) + if (showTips) " ▴" else " ▾",
        { showTips = !showTips }, Modifier.fillMaxWidth(),
    )
    if (!showTips) return
    for ((heading, body) in listOf(
        R.string.welcome_view_quick_start_navigation to R.string.welcome_view_quick_start_navigation_details,
        R.string.welcome_view_quick_start_selection_editing_title to R.string.welcome_view_quick_start_selection_editing_details,
        R.string.welcome_view_quick_start_tips_title to R.string.welcome_view_quick_start_tips_details,
    )) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(heading), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Kaleido.Ink)
            Text(stringResource(body), fontSize = 15.sp, lineHeight = 22.sp, color = Kaleido.Ink)
        }
    }
}

@Composable
private fun PermissionItem(
    title: String,
    description: String,
    isGranted: Boolean,
    buttonText: String,
    onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Kaleido.Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(description, color = Kaleido.Muted, fontSize = 15.sp)
        if (isGranted) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.CheckCircle, null, tint = Kaleido.Ink, modifier = Modifier.size(22.dp))
                Text(buttonText, color = Kaleido.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            TextAction(buttonText, onClick, Modifier.fillMaxWidth().padding(top = 4.dp), filled = true)
        }
    }
}

// ----------------------------------- //
// --------      Previews      ------- //
// ----------------------------------- //


@Preview(
    showBackground = true,
    name = "Setup Required"
)
@Composable
fun WelcomePreviewSetup() {
    MaterialTheme {
        WelcomeContent(
            filePermissionGranted = false,
            recommendedRefreshMode = false,
            refreshModeString = "Normal",
            onFilePermissionRequest = {},
            onRefreshModeRequest = {},
            onContinue = {}
        )
    }
}

@Preview(
    showBackground = true,
    name = "Ready to Go"
)
@Composable
fun WelcomePreviewReady() {
    MaterialTheme {
        WelcomeContent(
            filePermissionGranted = true,
            recommendedRefreshMode = true,
            refreshModeString = "Extreme",
            onFilePermissionRequest = {},
            onRefreshModeRequest = {},
            onContinue = {}
        )
    }
}
