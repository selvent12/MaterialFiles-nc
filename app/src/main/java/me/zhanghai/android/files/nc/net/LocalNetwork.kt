/*
 * nc fork: FTP and SFTP servers only on the local network (as for SMB).
 */

package me.zhanghai.android.files.nc.net

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

object LocalNetwork {
    /**
     * Resolves [host] and returns its address, if it is on the local network. The caller connects
     * to this address, not to the name again, so the check cannot be bypassed by a second lookup.
     *
     * @throws java.net.UnknownHostException if [host] does not resolve
     * @throws NotLocalNetworkException if [host] is not on the local network
     */
    @Throws(IOException::class)
    fun resolve(host: String): InetAddress {
        if (host.isBlank()) {
            throw UnknownHostException("Empty host")
        }
        val addresses = InetAddress.getAllByName(host)
        val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.first()
        if (!isLocal(address)) {
            throw NotLocalNetworkException(host)
        }
        return address
    }

    /** Private, link-local and loopback addresses, including IPv6 ULA (fc00::/7). */
    fun isLocal(address: InetAddress): Boolean =
        address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress ||
            (address is Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc)
}

class NotLocalNetworkException(val host: String) :
    IOException("Only local network servers are allowed: $host")
