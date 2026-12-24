# bloodstremio.torrent

A streaming-only BitTorrent v1 client in Blood: one thread, one `poll` loop, the chosen file served to the
player on `http://127.0.0.1:<port>/<random token>` while it downloads. Hosts drive it through `host.blood`
(the apps' `Torrent.java`) or `main.blood` (the CLI harness).

```
blood build bloodstremio.torrent.main -o bt
./bt 'torrent:<hex infohash>?idx=1&tr=udp%3A%2F%2Ftracker%3A1337' /tmp/cache 60 host tracker 203.0.113.1 dht 203.0.113.2 6881
```

## Conformance

Tests are in `*_tests.blood`; "e2e" is a run against libtorrent 2.1 as seeder (TCP, uTP, IPv6, padded and
multi-file torrents, a cache smaller than the file, DHT).

| BEP | Implemented | Omitted, and why | Test |
|---|---|---|---|
| 3 protocol | Bencoding with strict integers, hashes over the received bytes; handshake, all messages, keep-alive; interest kept exact; pipelined 16 KiB requests; endgame with cancels; choke: 3 best + 1 optimistic, 10 s / 30 s; announces with `started`, `completed` (only when the whole torrent is here), `stopped` | No incoming connections (the device is behind NAT): `port=1` is announced, as libtorrent does. HTTP redirects are not followed (SSRF). Dictionary key order is not enforced (no client does) | `bencode_tests`, `wire_tests`, `tracker_tests`, e2e |
| 5 DHT | Iterative `get_peers`, IPv4 and IPv6; transaction id and source address checked; `PORT` messages | No routing table, `announce_peer` or `ping`/`find_node` serving: read-only (BEP 43), a lookup starts from the bootstrap nodes each time | `dht_tests` (spec packets), e2e `--dht` |
| 6 fast | Have all/none, reject (and reject on our choke and cancel), allowed fast while choked, a piece never asked for closes | No suggest or allowed-fast of our own. A bitfield later than first is accepted, as libtorrent does | `wire_tests`, e2e |
| 7 IPv6 tracker | `peers6`, one announce per address family with the same `key` | `ipv4=`/`ipv6=` parameters (the BEP discourages them) | `tracker_tests`, e2e `--v6` |
| 9 metadata | Fetch by 16 KiB pieces, size by majority, SHA-1 before use; a sole poisoner is banned, then one peer at a time; serving with flood limit; magnet `xt` (hex, base32), `tr`, `x.pe` | — | `wire_tests` (spec examples), `link_tests`, e2e |
| 10 extensions | Handshake with `m`, `reqq`, `v`, `metadata_size`; ids per peer, additive updates | `p`, `yourip` (we do not listen) | `wire_tests` (spec example) |
| 11 PEX | Reads `added`/`added6`, one entry per IP | Sends none (optional; no listening peers to vouch for) | `wire_tests` |
| 12 multitracker | — | Magnet links have no tiers: every tracker is used at once (private: one at a time) | — |
| 15 UDP tracker | Connect/announce, IPv4 and IPv6, 60 s connection id, 15·2ⁿ s retransmits, random transaction ids, sender checked | Scrape, BEP 41 options | `tracker_tests`, e2e `--only udp` |
| 20 peer id | `-BS0100-` + 12 random | — | — |
| 23 compact | Compact and dictionary peer lists | Dictionary entries with host names are skipped | `tracker_tests` |
| 27 private | After the metadata: no DHT or PEX, tracker peers only, one tracker at a time, peers dropped when the one in use fails | The metadata of a magnet link may have come through the DHT before it says private (unavoidable) | `meta_tests`, `engine_tests` |
| 29 uTP | Outgoing connections, SYN/STATE/DATA/FIN/RESET, selective ACK, delay-based (LEDBAT) window, timeouts; TCP and uTP are tried in turn | No path MTU probing (1200 byte payload). We close with RESET rather than FIN. No incoming | `utp_tests`, e2e `--utp` |
| 32 IPv6 DHT | Separate lookup, `want`, `nodes6`, mixed `values` | The socket is not bound to one global address (we serve nothing) | `dht_tests`, e2e `--v6` |
| 42 DHT ids | Id remade from the external address agreed by 4 nodes; lookups end on secure nodes only | Voting on IPv6 addresses | `dht_tests` (spec vectors) |
| 43 read-only | `ro=1`, queries ignored, DHT bit not set | — | `dht_tests` |
| 47 padding | Padding never requested or chosen; symlinks have no bytes | `sha1` attribute (a hint only) | `meta_tests`, e2e `--padding` |
| 52 v2 | — | Addon infohashes are v1; hybrid torrents work through their v1 half | — |

Not spoken at all: MSE encryption, HTTPS and WebSocket trackers, web seeds, local service discovery.

Compared with libtorrent: the pipeline is 3 s of a peer's rate (`request_queue_time`), a piece failing
with several senders is fetched again from one peer (parole), DHT lookups take one node per /24
(`restrict_search_ips`), and loopback and private addresses are refused outright rather than only for odd
tracker paths (`ssrf_mitigation`).

## Threat model

Peers, trackers, DHT nodes, the torrent's own metadata and anything else on the device are hostile.

- **Data:** nothing is played or uploaded before its SHA-1 matches; the info dictionary must match the
  infohash. Liars are banned once they can be named.
- **Reaching inward (SSRF):** tracker, DHT and peer addresses that are loopback, private, link-local,
  shared, multicast or reserved are refused, after name resolution. Only the CLI's `--local` lifts this.
- **The local server:** loopback only, a 128-bit random path, `Host` must be the address (DNS rebinding).
- **One address, one peer:** candidates and bans go by IP address, so a list of many ports for one host
  neither fills the peer slots nor aims connections at it.
- **The device's own apps:** one without the token can only make room for itself (it evicts other
  connections that have not shown the token, never the player's). A sustained flood of the port can
  still delay a new player connection.
- **Limits:** 50 peers, 8 player connections, 270 kB messages, 8 MiB metadata, 2²¹ pieces, bounded queues
  per peer; disk within the free space given (old pieces are evicted), in one unlinked file named by
  infohash, never by a name from the torrent; upload of verified pieces at most 512 kB/s to 4 peers.
- **Guessing:** ids, transaction ids, keys and the token come from `getrandom`.
- **Not defended:** privacy. Peers and trackers see the device's IP address and what it downloads, and
  the peer wire protocol is not encrypted. The setting is off by default for that reason.
