package com.tunnelnet

import android.content.Context
import com.tunnelnet.client.ControlClient
import com.tunnelnet.host.Pairing
import com.tunnelnet.license.LicenseManager

/** Liga as peças compartilhadas (uma vez por processo), venha o início da tela, de um serviço ou do sistema. */
object AppInit {
    @Volatile private var done = false

    @Synchronized
    fun ensure(ctx: Context) {
        if (done) return
        val app = ctx.applicationContext
        I18n.init(app)
        Creator.init(app)
        Alerts.init(app)
        ControlClient.initDeviceId(app)
        Vault.init(app)
        Group.init(app)
        ChatStore.init(app)
        Pairing.init(app)
        LicenseManager.init(app)
        done = true
    }
}
