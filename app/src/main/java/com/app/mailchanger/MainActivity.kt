package com.app.mailchanger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.app.mailchanger.ui.screens.ConfigScreen
import com.app.mailchanger.ui.screens.InputScreen
import com.app.mailchanger.ui.screens.ResultsScreen
import com.app.mailchanger.ui.theme.MailChangerTheme
import com.app.mailchanger.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MailChangerTheme {
                AppNavHost(viewModel)
            }
        }
    }
}

/** PRD §6 — NavHost with 3 destinations: input, config, results. */
@Composable
fun AppNavHost(viewModel: MainViewModel) {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = "input") {
        composable("input") {
            InputScreen(
                viewModel = viewModel,
                onOpenConfig = { navController.navigate("config") },
                onRun = { accounts ->
                    viewModel.start(accounts)
                    navController.navigate("results")
                }
            )
        }
        composable("config") {
            ConfigScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }
        composable("results") {
            ResultsScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
