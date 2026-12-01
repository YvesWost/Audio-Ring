/*
 *    Copyright 2022-2024 mkckr0 <https://github.com/mkckr0>
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package io.github.mkckr0.audio_share_app.ui.screen

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.mkckr0.audio_share_app.R
import kotlinx.serialization.Serializable

sealed class Route {
    @Serializable
    data object Connect : Route()

    @Serializable
    data object Listen : Route()

    @Serializable
    data object Receive : Route()

    @Serializable
    data object Settings : Route()
}

data class TopLevelRoute(val label: String, val icon: ImageVector, val route: Route)

@Composable
fun MainScreen() {
    val context = LocalContext.current
    val topLevelRoutes = listOf(
        TopLevelRoute(context.getString(R.string.label_tab_connect), Icons.Default.Link, Route.Connect),
        TopLevelRoute(context.getString(R.string.label_tab_listen), Icons.Default.Podcasts, Route.Listen),
        TopLevelRoute(
            context.getString(R.string.label_tab_receive),
            Icons.AutoMirrored.Filled.VolumeUp,
            Route.Receive
        ),
        TopLevelRoute(context.getString(R.string.label_settings), Icons.Default.Settings, Route.Settings),
    )

    val navController = rememberNavController()
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            NavigationBar {
                val navBackStackEntry by navController.currentBackStackEntryAsState()
                val currentDestination = navBackStackEntry?.destination
                topLevelRoutes.forEach { topLevelRoute ->
                    NavigationBarItem(
                        selected = currentDestination?.hierarchy?.any { it.hasRoute(topLevelRoute.route::class) } == true,
                        onClick = {
                            navController.navigate(topLevelRoute.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(topLevelRoute.icon, null) },
                        label = { Text(topLevelRoute.label) }
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Route.Connect,
            modifier = Modifier.padding(innerPadding),
            enterTransition = { fadeIn(animationSpec = tween(100)) },
            exitTransition = { fadeOut(animationSpec = tween(100)) },
        ) {
            composable<Route.Connect> { ConnectScreen() }
            composable<Route.Listen> { ListenScreen() }
            composable<Route.Receive> { ReceiveScreen() }
            composable<Route.Settings> { SettingsScreen() }
        }
    }
}

@Preview
@Composable
fun MainScreenPreview() {
    MainScreen()
}
