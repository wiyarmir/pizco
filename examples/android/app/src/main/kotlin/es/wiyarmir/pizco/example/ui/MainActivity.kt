package es.wiyarmir.pizco.example.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import es.wiyarmir.pizco.example.session.SessionOwner

class MainActivity : ComponentActivity() {
  /**
   * The owner is retained across activity recreation, and with it the repository, the store, the
   * adapter's HTTP client and any operation in flight.
   */
  private val owner: SessionOwner by viewModels { SessionOwner.Factory(this) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent { MaterialTheme { SessionScreen(owner, modifier = TestOverlay.rootModifier) } }
  }
}
