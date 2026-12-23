package online.liukoushuiblog.hub.core.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

data class LocationResult(
    val latitude: Double,
    val longitude: Double,
    val cityName: String? = null,
    val ageMillis: Long = 0L,
    val isStale: Boolean = false
)

object LocationHelper {

    internal const val STALE_LOCATION_THRESHOLD_MS = 1800000L

    internal fun evaluateFreshness(
        locationTimeMillis: Long,
        nowMillis: Long,
        usedLastKnownFallback: Boolean
    ): Pair<Long, Boolean> {
        val ageMillis = if (locationTimeMillis > 0L && nowMillis >= locationTimeMillis) {
            nowMillis - locationTimeMillis
        } else {
            0L
        }
        val isStale = usedLastKnownFallback && ageMillis > STALE_LOCATION_THRESHOLD_MS
        return ageMillis to isStale
    }

    fun hasLocationPermission(context: Context): Boolean {
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineGranted || coarseGranted
    }

    @SuppressLint("MissingPermission")
    suspend fun getCurrentLocation(context: Context): LocationResult? = withContext(Dispatchers.IO) {
        if (!hasLocationPermission(context)) return@withContext null

        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return@withContext null

        var bestLocation: Location? = null

        // 1. 优先尝试获取最近的已知位置（无等待，零延迟秒开）
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        for (provider in providers) {
            if (locationManager.isProviderEnabled(provider)) {
                try {
                    val loc = locationManager.getLastKnownLocation(provider)
                    if (loc != null) {
                        if (bestLocation == null || loc.time > bestLocation.time) {
                            bestLocation = loc
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        // 2. 如果已知位置不存在或已过期超过 30 分钟，尝试单次快速实时定位（最多等待 3 秒）
        val nowMillis = System.currentTimeMillis()
        val isInitialStale = bestLocation == null || (nowMillis - bestLocation.time) > STALE_LOCATION_THRESHOLD_MS
        var usedLastKnownFallback = bestLocation != null
        if (isInitialStale) {
            val freshLocation = withTimeoutOrNull(3000L) {
                suspendCancellableCoroutine<Location?> { cont ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val cancellationSignal = CancellationSignal()
                        cont.invokeOnCancellation { cancellationSignal.cancel() }
                        val executor = ContextCompat.getMainExecutor(context)
                        val provider = if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                            LocationManager.NETWORK_PROVIDER
                        } else {
                            LocationManager.GPS_PROVIDER
                        }
                        try {
                            locationManager.getCurrentLocation(
                                provider,
                                cancellationSignal,
                                executor
                            ) { loc ->
                                if (cont.isActive) cont.resume(loc)
                            }
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    } else {
                        val listener = object : LocationListener {
                            override fun onLocationChanged(location: Location) {
                                try { locationManager.removeUpdates(this) } catch (_: Exception) {}
                                if (cont.isActive) cont.resume(location)
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                            override fun onProviderEnabled(provider: String) {}
                            override fun onProviderDisabled(provider: String) {}
                        }
                        cont.invokeOnCancellation {
                            try { locationManager.removeUpdates(listener) } catch (_: Exception) {}
                        }
                        val provider = if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                            LocationManager.NETWORK_PROVIDER
                        } else {
                            LocationManager.GPS_PROVIDER
                        }
                        try {
                            locationManager.requestSingleUpdate(provider, listener, android.os.Looper.getMainLooper())
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
            }
            if (freshLocation != null) {
                bestLocation = freshLocation
                usedLastKnownFallback = false
            }
        }

        val finalLoc = bestLocation ?: return@withContext null
        currentCoroutineContext().ensureActive()
        val (ageMillis, isStaleResult) = evaluateFreshness(
            locationTimeMillis = finalLoc.time,
            nowMillis = System.currentTimeMillis(),
            usedLastKnownFallback = usedLastKnownFallback
        )

        // 3. 逆地理编码（为同步 Geocoder 增设超时隔离与取消传播保护，2026-12-09 N3）
        val cityName: String? = try {
            withTimeoutOrNull(1200L) {
                currentCoroutineContext().ensureActive()
                if (Geocoder.isPresent()) {
                    val geocoder = Geocoder(context, Locale.CHINESE)
                    @Suppress("DEPRECATION")
                    val addresses = geocoder.getFromLocation(finalLoc.latitude, finalLoc.longitude, 1)
                    val address = addresses?.firstOrNull()
                    if (address != null) {
                        address.locality
                            ?: address.subAdminArea
                            ?: address.adminArea
                            ?: address.subLocality
                    } else null
                } else null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }

        LocationResult(
            latitude = finalLoc.latitude,
            longitude = finalLoc.longitude,
            cityName = cityName,
            ageMillis = ageMillis,
            isStale = isStaleResult
        )
    }
}
