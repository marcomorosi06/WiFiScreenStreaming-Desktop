/*
 * Copyright (c) 2026 Marco Morosi
 *
 * Licensed under the EUPL, Version 1.2 or - as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */
import java.security.SecureRandom
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/*
 * Module: platform/network
 *
 * Announces the transmitter on the local network with mDNS, so receivers
 * can list it without typing an address. Privacy rules of this module:
 *  - only on the addresses this PC has on a local network, never anywhere
 *    else (mDNS itself never leaves the link);
 *  - only while the transmitter is free: the announcement is withdrawn as
 *    soon as a session opens (see ScreenServer.silence);
 *  - it says as little as possible: the name the person sees in the
 *    settings, the port and the protocol version. Not the computer's host
 *    name, not the codec, not the frame rate, not the audio port.
 */

const val SERVICE_TYPE = "_wfss._tcp.local."

class Advertiser(
    private val opt: Options,
    private val onEvent: (String) -> Unit
) {

    private val instances = ArrayList<JmDNS>()

    fun start(addresses: List<LocalAddress>) {
        if (addresses.isEmpty()) return
        val name = deviceName(opt)

        // mDNS also publishes a host name for the address. The computer's
        // own is not used: a label made for this run says nothing about it.
        val label = "wfss-" + randomLabel()

        val props = mapOf(
            "wfss" to Wfss.VERSION.toString(),
            "name" to name
        )

        for (local in addresses) {
            if (local.kind == LinkKind.VIRTUAL) continue
            runCatching {
                val jmdns = JmDNS.create(Lan.require(local.address), label)
                val suffix = if (local.kind == LinkKind.USB) " USB" else ""
                val info = ServiceInfo.create(SERVICE_TYPE, name + suffix, opt.port, 0, 0, props)
                jmdns.registerService(info)
                synchronized(instances) { instances.add(jmdns) }
                onEvent("mDNS: announced on ${local.address} as \"$name$suffix\"")
            }.onFailure {
                onEvent("mDNS: could not announce on ${local.address}: ${it.message}")
            }
        }
    }

    fun stop() {
        val all = synchronized(instances) {
            val copy = ArrayList(instances)
            instances.clear()
            copy
        }
        for (jmdns in all) {
            runCatching { jmdns.unregisterAllServices() }
            runCatching { jmdns.close() }
        }
    }

    private fun randomLabel(): String {
        val bytes = ByteArray(4)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
