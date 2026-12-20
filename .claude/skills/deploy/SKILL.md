---
name: deploy
description: Deploy a vraimo release to the production server over SSH (check out the release tag, npm ci, build, restart). Server settings come from the git-ignored deploy.env. Takes an optional version, e.g. /deploy 0.6.0; without one, deploys the latest release tag.
argument-hint: [version, default latest release tag]
disable-model-invocation: true
---

# Deploy vraimo $ARGUMENTS

Deploys a release tag to the production server: SSH in, check out the tag, `npm ci`, `npm run build`, then run
the restart command. Settings are in `deploy.env` in the project root (git ignored); `deploy.env.template` lists
them; `docs/deploy.md` explains the setup. SSH keys come from the user's home folder as ssh finds them (`~/.ssh/config`, `~/.ssh/id_*`, ssh-agent).

Shell state does not carry between Bash calls, so start every command with this loader (run from the project
root). It reads `deploy.env` and fills in the defaults from `deploy.env.template`:

```bash
source ./deploy.env
: "${VRAIMO_DEPLOY_PATH:=~/vraimo}" "${VRAIMO_DEPLOY_RESTART:=systemctl restart vraimo}" \
  "${VRAIMO_DEPLOY_STATUS:=systemctl status vraimo}" "${VRAIMO_DEPLOY_PORT:=22}"
remote() { ssh -o BatchMode=yes -o ConnectTimeout=10 -p "$VRAIMO_DEPLOY_PORT" "$VRAIMO_DEPLOY_HOST" "$1"; }
```

`$VRAIMO_DEPLOY_PATH` stays unquoted inside the remote commands so `~` expands on the server. Never print or
log anything else from the user's home folder (keys, ssh config contents).

## 0. Preflight (local)

- If `deploy.env` does not exist, stop: tell the user to copy `deploy.env.template` to `deploy.env` and fill
  it in.
- If `VRAIMO_DEPLOY_HOST` is empty or still `vraimo@example.com`, stop and ask the user to set it.
- Tag: if a version was given, it must be `MAJOR.MINOR.PATCH` (no leading `v`); the tag is `vVERSION`.
  Otherwise use the latest release tag: `git fetch --tags -q origin && git tag -l 'v*' --sort=-v:refname | head -1`.
- Check that the tag is on GitHub, because the server fetches from origin:
  `git ls-remote --tags origin refs/tags/TAG` must print a line. If not, stop (has `/release` been run and
  pushed?).
- Check SSH: `remote true`. If it fails, show the error and stop. A password or passphrase prompt fails
  under BatchMode: ask the user to load the key into ssh-agent (`! ssh-add`) or fix `~/.ssh/config`.

## 1. Server state (read-only)

```bash
remote "cd $VRAIMO_DEPLOY_PATH && git describe --tags --always && git status --porcelain"
remote "$VRAIMO_DEPLOY_STATUS"
```

- If `git status --porcelain` prints anything, stop: the checkout on the server has local changes. Show them
  and ask the user what to do; never discard them yourself.
- If the server is already on TAG, say so and ask whether to rebuild and restart anyway.
- Note whether the status command shows the server running (a non-zero exit, such as 3 from
  `systemctl status` for an inactive unit, means it isn't).

## 2. Confirm

Show the host, path, current version → TAG, and the restart command. Say that the restart interrupts live
viewers, and that running recordings pause briefly and then continue (the server stops them cleanly and resumes
them on start: REC in `docs/server-spec.md`). **Ask the user for confirmation before continuing.**

## 3. Deploy

Use a long timeout (10 minutes): `npm ci` builds native modules.

```bash
remote "set -e; cd $VRAIMO_DEPLOY_PATH; git fetch --tags origin; git checkout --detach TAG; npm ci; npm run build; $VRAIMO_DEPLOY_RESTART"
```

If it fails, stop and report the failing step and its output. Before the restart step the server keeps running
the old build from memory, but its files on disk are now changed, so tell the user the server is between
versions and must not be restarted until the problem is fixed (or the previous tag is checked out and built
again). If only the restart failed (for example it needs a password for sudo), tell the user to run it
themselves with `! ssh -t -p PORT HOST 'RESTART'`, then continue with step 4.

## 4. Verify

Wait about 5 seconds, then:

```bash
remote "cd $VRAIMO_DEPLOY_PATH && git describe --tags"
remote "$VRAIMO_DEPLOY_STATUS"
```

The version must equal TAG and the status command must show the server running. Report the deployed version,
or what is wrong.

## Assumptions

- The server has git, Node.js and ffmpeg, and the checkout at `VRAIMO_DEPLOY_PATH` was cloned from the same
  GitHub repository, with its `config.json` (git ignored) in place.
- The SSH user owns the checkout and can run the restart and status commands without a password prompt (for
  example a systemd user unit, a polkit rule, or a sudoers rule when the commands use sudo).
