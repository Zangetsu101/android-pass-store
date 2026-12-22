# Encrypt and push login edits

The Android client writes a login edit as an encrypted file, commits the
selected path with the imported key's first UID, and pushes from the app's
background scope. The local commit is the save boundary. The entry detail can
show the saved content immediately, and a failed push leaves the commit
available for the next manual sync. A pending commit exists only
in the clone until GitHub accepts it. The backup policy in
[ADR 0002](0002-threat-model.md) still applies.

Each entry inherits recipients from its nearest `.gpg-id`. The app encrypts
only when every recipient resolves to the imported key, because overwriting
an entry in a shared folder with ciphertext for one recipient would cut off
everyone else. The app uses the public certificate and encrypts to subkeys
whose private material is present locally, so saving an already open draft
works after the decryption session ends. The draft stays in memory, and the
working copy and Git history receive only ciphertext.

Clone, sync, commit, push, and discard share a lock. The write checks the current
ciphertext against the form's original version while holding the lock so a
sync cannot cause the form to overwrite a newer version silently.

A sync fetches the tracked branch, rebases unpushed commits if the remote
advanced, then pushes. This keeps local edits when the two histories changed
different entries. When both histories change the same encrypted entry, sync
cannot combine the ciphertexts safely. Sync keeps the local commits and
reports the conflict. The conflict sheet of the entry browser lists the unpushed commits that the
reset will remove. The user can review them before they confirm the reset.

The push after a save fails when the remote has commits that the device does
not have. This is common when the user edits the store on more than one device.
The user can only fix it with a sync, so the app runs that sync itself, one time
for each save and under the same lock. No other push error starts a sync,
because a sync cannot fix a missing network or a key without write access.
