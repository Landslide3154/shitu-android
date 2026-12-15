package com.landslide.shitu.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.landslide.shitu.ui.OnboardingPrefs

/**
 * 缩略图用的相册读取权限：等真的有记录要显示缩略图时才问，且整个安装只问一次。
 * 返回一个版本号，授权后递增，交给 [FileThumbnail] 的 `refreshKey` 让已经显示占位图的缩略图重新解码。
 */
@Composable
fun rememberThumbnailPermissionRefresh(active: Boolean): Int {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { version++ }
    LaunchedEffect(active) {
        if (active &&
            ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED &&
            !OnboardingPrefs.mediaAsked(context)
        ) {
            OnboardingPrefs.markMediaAsked(context)
            launcher.launch(permission)
        }
    }
    return version
}
