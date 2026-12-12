package com.freeftp.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

@Composable
fun NavigationMenuButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("open-navigation")) {
        Icon(Icons.Default.Menu, contentDescription = "打开导航菜单")
    }
}
