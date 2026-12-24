# bloodstremio.torrent

A streaming-only BitTorrent v1 client in Blood: one thread, one `poll` loop, the chosen file served to the
player on `http://127.0.0.1:<port>/<random token>` while it downloads. Hosts drive it through `host.blood`
(the apps' `Torrent.java`) or `main.blood` (the CLI harness).

```
blood build bloodstremio.torrent.main -o bt
./bt 'torrent:<hex infohash>?idx=1&tr=udp%3A%2F%2Ftracker%3A1337' /tmp/cache 60 host tracker 203.0.113.1 dht 203.0.113.2 6881
```

The link is `torrent:<40 hex>?idx=N&ep=S.E&tr=…`. `idx` names the file; without it, `ep` picks the largest
video whose name has `SxxEyy` or `SxEyy`, and failing that the largest video plays. Magnet links are not
read.

## Conformance

Tests are in `*_tests.blood`; "e2e" is a run against libtorrent 2.1 as seeder (IPv6, padded and multi-file
torrents, a cache smaller than the file, DHT).

| BEP | Implemented | Omitted, and why | Test |
|---|---|---|---|
| 3 protocol | Bencoding with strict integers, hashes over the received bytes; handshake, all messages, keep-alive; interest kept exact; pipelined 16 KiB requests, a block never asked for closes; endgame with cancels; choke: 3 best + 1 optimistic, 10 s / 30 s; announces with `started`, `completed` (only when the whole torrent is here), `stopped` | No incoming connections (the device is behind NAT): `port=1` is announced, as libtorrent does. HTTP redirects are not followed (SSRF). Dictionary key order is not enforced (no client does) | `bencode_tests`, `wire_tests`, `tracker_tests`, `engine_tests`, e2e |
| 5 DHT | Iterative `get_peers`, IPv4 and IPv6; transaction id and source address checked; a new round also asks the closest nodes that answered the last | No routing table, `announce_peer` or `ping`/`find_node` serving: read-only (BEP 43). `PORT` is ignored (we never set the DHT bit) | `dht_tests` (spec packets), e2e `--dht` |
| 6 fast | Have all/none, reject (and reject on our choke and cancel), allowed fast while choked | No suggest or allowed-fast of our own. A bitfield later than first is accepted, as libtorrent does | `wire_tests`, e2e |
| 7 IPv6 tracker | `peers6`, one announce per address family with the same `key` | `ipv4=`/`ipv6=` parameters (the BEP discourages them) | `tracker_tests`, e2e `--v6` |
| 9 metadata | Up to 4 peers each send the whole dictionary into a copy of its own; SHA-1 before use; a wrong copy bans its sender; serving with flood limit | — | `wire_tests` (spec examples), `engine_tests`, e2e |
| 10 extensions | Handshake with `m`, `reqq`, `v`, `metadata_size`; ids per peer, additive updates | `p`, `yourip` (we do not listen) | `wire_tests` (spec example) |
| 11 PEX | Reads `added`/`added6`, at most 50 addresses from one peer | Sends none (optional; no listening peers to vouch for) | `wire_tests` |
| 12 multitracker | — | The link has no tiers: every tracker is used at once (private: one at a time) | — |
| 15 UDP tracker | Connect/announce, IPv4 and IPv6, 60 s connection id, 15·2ⁿ s retransmits (2 for a private torrent), random transaction ids, sender checked | Scrape, BEP 41 options | `tracker_tests`, e2e `--only udp` |
| 20 peer id | `-BS0100-` + 12 random | — | — |
| 23 compact | Compact and dictionary peer lists | Dictionary entries with host names are skipped | `tracker_tests` |
| 27 private | After the metadata: no DHT or PEX, tracker peers only, one tracker at a time, peers dropped on moving to another tracker host, no early re-announce | — | `meta_tests`, `engine_tests` |
| 32 IPv6 DHT | Separate lookup, `want`, `nodes6`, mixed `values` | The socket is not bound to one global address (we serve nothing) | `dht_tests`, e2e `--v6` |
| 42 DHT ids | Lookups end on secure nodes only | Our own id is random: nodes are told to serve such requesters too | `dht_tests` (spec vectors) |
| 43 read-only | `ro=1`, queries ignored, DHT bit not set | — | `dht_tests` |
| 47 padding | Padding never requested or chosen; symlinks have no bytes | `sha1` attribute (a hint only) | `meta_tests`, e2e `--padding` |
| 52 v2 | — | Addon infohashes are v1; hybrid torrents work through their v1 half | — |

Not spoken at all: uTP, magnet links, MSE encryption, HTTPS and WebSocket trackers, web seeds, local
service discovery.

Compared with libtorrent: the pipeline is 3 s of a peer's rate (`request_queue_time`); a peer silent on a
block the player waits on is snubbed and kept off such blocks; a piece failing with several senders is
fetched again from one fast peer (parole) and the liar named by its block once it passes (`smart_ban`);
with every slot taken, a peer giving nothing makes room (`peer_turnover`); DHT lookups take one node per
/24 (`restrict_search_ips`); and loopback and private addresses are refused outright rather than only for
odd tracker paths (`ssrf_mitigation`).

## Threat model

Peers, trackers, DHT nodes, the torrent's own metadata and anything else on the device are hostile.

- **Data:** nothing is played or uploaded before its SHA-1 matches; the info dictionary must match the
  infohash. A sole sender of a bad piece or dictionary is banned at once; one who spoils a shared piece,
  once the good piece shows which block differed.
- **Stalling:** a peer that owes a block the player waits on and sends nothing for 4 s loses it; one that
  only trickles shares it (the one peer of a suspect piece keeps it up to 20 s while nobody faster has
  it). Each metadata copy is fetched on its own, and after a minute makes way for a peer not yet asked.
- **Reaching inward (SSRF):** tracker, DHT and peer addresses that are loopback, private, link-local,
  shared, multicast or reserved are refused, after name resolution, and so are trackers, DHT nodes and
  peers on the device's own IPv6 /56. An HTTP tracker's path must have a segment starting with `ann`,
  without `%`, `\` or dot segments, so a link cannot send an arbitrary request. Only the CLI's `--local`
  lifts the address rules. Not covered: a router that answers its own public IPv4 address from inside.
- **The local server:** loopback only, a 128-bit random path, `Host` must be the address (DNS rebinding).
- **One host, one peer:** candidates and bans go by IPv4 address and IPv6 /64, so many ports or addresses
  of one host neither fill the peer slots nor aim connections at it. Trackers' addresses are tried before
  others and take the place of untried ones when the list is full.
- **The device's own apps:** one without the token can only make room for itself (it evicts other
  connections that have not shown the token, never the player's). A sustained flood of the port can
  still delay a new player connection.
- **Limits:** 50 peers, 8 player connections, 64 kB messages, 8 MiB metadata (4 copies at once), 419,430
  pieces, bounded queues per peer; disk within the free space given (old pieces are evicted, a quarter of
  the room stays behind the player), in one unlinked file named by infohash, never by a name from the
  torrent; upload of verified pieces at most 512 kB/s to 4 peers.
- **Guessing:** ids, transaction ids, keys and the token come from `getrandom`.
- **VPN only** (the apps' setting): every socket that leaves the device is bound to the VPN's IPv4 address,
  so when the VPN goes the kernel refuses to send, whether or not the app has noticed; there is no IPv6,
  and names are looked up over the VPN. A split tunnel is refused. Tying the whole process to the VPN
  (`bindProcessToNetwork`) is not enough: after a drop Android gives new sockets no tie at all.
- **Not defended:** privacy. Peers and trackers see the device's IP address and what it downloads, and
  the peer wire protocol is not encrypted. The setting is off by default for that reason.
