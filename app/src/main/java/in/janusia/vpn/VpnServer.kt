package in.janusia.vpn

data class VpnServer(
    val id: String,
    val city: String,
    val protocol: String,
    val latencyMs: Int,
    val endpoint: String
)

object ServerCatalog {
    val servers = listOf(
        VpnServer("in-mum-1", "Mumbai - Node 1", "WireGuard", 18, "mum1.janusia.in:51820"),
        VpnServer("sg-sin-1", "Singapore - Node 2", "OpenVPN", 42, "sin1.janusia.in:443"),
        VpnServer("de-fra-1", "Frankfurt - Node 3", "WireGuard", 125, "fra1.janusia.in:51820"),
        VpnServer("us-nyc-1", "New York - Node 4", "OpenVPN", 188, "nyc1.janusia.in:443")
    )
}
