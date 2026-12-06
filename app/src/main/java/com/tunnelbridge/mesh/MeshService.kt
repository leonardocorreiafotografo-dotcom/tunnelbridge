package com.tunnelbridge.mesh

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.tunnelbridge.AppState
import com.tunnelbridge.Notif
import com.tunnelbridge.t

/** Serviço em primeiro plano da malha: mantém o Bluetooth (e o GPS, se o usuário quiser) ligados com a tela apagada. */
class MeshService : Service() {
    companion object {
        const val ACTION_STOP = "com.tunnelbridge.mesh.STOP"
        const val EXTRA_ROLE = "role"

        fun start(ctx: Context, role: String) {
            MeshManager.setWanted(true, role)
            try {
                ctx.startForegroundService(Intent(ctx, MeshService::class.java).putExtra(EXTRA_ROLE, role))
            } catch (e: Exception) {
                AppState.log("mesh: não iniciou (${e.message})")
            }
        }

        fun stop(ctx: Context) {
            MeshManager.setWanted(false, MeshManager.wantedRole())
            ctx.startService(Intent(ctx, MeshService::class.java).setAction(ACTION_STOP))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            MeshManager.setWanted(false, MeshManager.wantedRole())
            MeshManager.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        MeshManager.init(this)
        val role = intent?.getStringExtra(EXTRA_ROLE) ?: MeshManager.wantedRole()
        val stopI = Intent(this, MeshService::class.java).setAction(ACTION_STOP)
        val n = Notif.build(this, t("mesh.notif.title"), t("mesh.notif.starting"), stopI)
        try {
            var type = 0
            if (Build.VERSION.SDK_INT >= 29) {
                type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (MeshManager.locMode() >= 1 && MeshManager.hasLocationPermission()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            ServiceCompat.startForeground(this, Notif.ID_MESH, n, type)
        } catch (e: Exception) {
            AppState.log("mesh: serviço em primeiro plano recusado (${e.message})")
            stopSelf()
            return START_NOT_STICKY
        }
        MeshManager.start(this, role)
        MeshManager.updateLocation()
        return START_STICKY
    }

    override fun onDestroy() {
        MeshManager.stop()
        super.onDestroy()
    }
}
