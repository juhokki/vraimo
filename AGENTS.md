# Agent instructions

## Client changes

Vraimo has more than one client: the web client (`web/`) and the Android client (`android/`).
[docs/client-spec.md](docs/client-spec.md) describes what every client must do.

When you change client behaviour or UI:

1. **Update the spec first.** Add or change the feature in `docs/client-spec.md` before you touch client
   code. Keep its feature IDs and checklists consistent.
2. **Implement it in every client.** Make the change in all clients unless the user says to change only
   some of them.
3. **Verify against the spec.** Check each client you changed against the updated spec items, and build,
   lint and run it (`npm run lint` for the server and web client, `./gradlew lint` in `android/`). Clients must stay in sync with the spec: if a client and the spec disagree, fix one of
   them rather than leaving the mismatch.

## Server changes

[docs/server-spec.md](docs/server-spec.md) describes what the server must do. When you change server behaviour or
its API, update that spec first, keeping its feature IDs and checklists consistent. Then check the server against
it and run `npm run lint` and `npm run build`. If the change affects what clients see, also update the
"Server rules for clients" section of `docs/client-spec.md` and the clients, as above.
