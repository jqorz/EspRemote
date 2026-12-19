package com.esp32remote.app.data

import android.content.Context
import com.esp32remote.app.provisioning.NodeOnboarding
import com.esp32remote.app.provisioning.Provisioner

/** The long lived objects of the app: session, cloud client and Bluetooth provisioning. */
class AppContainer(context: Context) {
    val session = SessionStore(context)
    val api = RainMakerApi(session)
    val provisioner = Provisioner(context.applicationContext)
    val onboarding = NodeOnboarding(provisioner, api)

    /** Values written to nodes that the nodes have not confirmed yet; shared by every screen. */
    val pending = PendingWrites()
}
