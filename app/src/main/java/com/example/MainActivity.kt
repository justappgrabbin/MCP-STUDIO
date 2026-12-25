package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.security.CredentialVault
import com.example.core.security.configureAppCheck
import com.example.data.local.LocalTerminalEngine
import com.example.data.remote.DeploymentClient
import com.example.data.remote.ExternalAiProviderClient
import com.example.data.remote.GitHubApiClient
import com.example.data.remote.GoogleDriveClient
import com.example.data.remote.McpClient
import com.example.data.repository.StudioRepository
import com.example.domain.ai.AiWorkforceEngine
import com.example.ui.components.AuthScreen
import com.example.ui.components.StudioMainScreen
import com.example.ui.theme.MCPStudioTheme
import com.example.ui.viewmodel.StudioViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Configure Firebase App Check before rendering Compose UI, creating ViewModels, or Firebase calls
        configureAppCheck(this, intent)

        setContent {
            MCPStudioTheme {
                AppContent()
            }
        }
    }
}

@Composable
fun AppContent() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        val uid = user.uid
        key(uid) {
            val viewModel: StudioViewModel = viewModel(
                key = uid,
                factory = viewModelFactory {
                    initializer {
                        val app = checkNotNull(this[APPLICATION_KEY]) {
                            "APPLICATION_KEY missing from CreationExtras"
                        }
                        val dbId = app.getString(R.string.firestore_database_id)
                        val db = FirebaseFirestore.getInstance(dbId)
                        val repository = StudioRepository(db)
                        val vault = CredentialVault(app)
                        val ghClient = GitHubApiClient()
                        val mcpClient = McpClient()
                        val depClient = DeploymentClient(ghClient)
                        val driveClient = GoogleDriveClient()
                        val terminalEngine = LocalTerminalEngine(app)
                        val externalAi = ExternalAiProviderClient()
                        val aiEngine = AiWorkforceEngine(externalAi, vault)
                        StudioViewModel(
                            applicationContext = app,
                            currentUserId = uid,
                            userDisplayName = user.displayName ?: "Studio Operator",
                            userEmail = user.email.orEmpty(),
                            repository = repository,
                            credentialVault = vault,
                            gitHubClient = ghClient,
                            mcpClient = mcpClient,
                            deploymentClient = depClient,
                            terminalEngine = terminalEngine,
                            aiEngine = aiEngine,
                            googleDriveClient = driveClient
                        )
                    }
                }
            )
            StudioMainScreen(
                viewModel = viewModel,
                onSignedOut = { currentUser = null }
            )
        }
    }
}
