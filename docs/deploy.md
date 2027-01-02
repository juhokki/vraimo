# Deploy guide

The `/deploy` skill in Claude Code updates the production server to a release: it connects over SSH, checks out
the release tag, runs `npm ci` and `npm run build`, and restarts the server. This guide covers the one-time
setup on your machine and on the server, and how to run it.

## 1. Server

Set up the server once, as in the README's
[Running as a systemd service](../README.md#running-as-a-systemd-service), with these differences:

- Clone the repository as the user that SSH logs in as (the default is `vraimo`), into the path you will put
  in `deploy.env` (the default is `~/vraimo`, i.e. `/home/vraimo/vraimo`):

  ```sh
  sudo -iu vraimo git clone https://github.com/juhokki/vraimo.git ~/vraimo
  ```

  The server fetches tags from this remote, so it must be able to reach it without a password (a public
  HTTPS URL is simplest).
- Put `config.json` in the checkout (it is git ignored, so deploys leave it alone), or set `CONFIG_PATH` in
  the unit.
- In the systemd unit, set `WorkingDirectory` to the checkout, e.g. `/home/vraimo/vraimo`.
- Never edit files in the checkout by hand: `/deploy` stops when the checkout has local changes.

## 2. SSH key

`/deploy` uses the keys in your home folder (`~/.ssh`, ssh-agent) and never asks for a password, so log-in
must work without one.

1. Create a key if you don't have one:

   ```sh
   ssh-keygen -t ed25519
   ```

2. Copy the public key to the server's deploy user:

   ```sh
   ssh-copy-id vraimo@your.server
   ```

3. If the key has a passphrase, load it into ssh-agent before deploying (in Claude Code: `! ssh-add`).
4. Optional: add a host alias to `~/.ssh/config`, and use the alias as `VRAIMO_DEPLOY_HOST`:

   ```
   Host vraimo-prod
       HostName your.server
       User vraimo
       Port 22
       IdentityFile ~/.ssh/id_ed25519
   ```

5. Check that log-in works without a prompt:

   ```sh
   ssh -o BatchMode=yes vraimo@your.server true && echo ok
   ```

## 3. Permission to restart

The deploy user must be able to run the restart command without a password. vraimo runs as a system
service, so a plain `systemctl restart vraimo` needs one of the following.

**A polkit rule (recommended).** The restart command stays `systemctl restart vraimo`. Save as
`/etc/polkit-1/rules.d/50-vraimo.rules`:

```js
polkit.addRule(function (action, subject) {
    if (action.id == "org.freedesktop.systemd1.manage-units" &&
        action.lookup("unit") == "vraimo.service" &&
        subject.user == "vraimo") {
        var verb = action.lookup("verb");
        if (verb == "start" || verb == "stop" || verb == "restart") {
            return polkit.Result.YES;
        }
    }
});
```

polkit reads the rule straight away. Check it as the deploy user with `systemctl restart vraimo`.

**A sudoers rule.** Set `VRAIMO_DEPLOY_RESTART="sudo systemctl restart vraimo"` and add, with
`sudo visudo -f /etc/sudoers.d/vraimo`:

```
vraimo ALL=(root) NOPASSWD: /usr/bin/systemctl restart vraimo
```

The status command, `systemctl status vraimo`, needs no extra rights.

## 4. Settings: `deploy.env`

Copy the template in the project root and fill it in:

```sh
cp deploy.env.template deploy.env
```

`deploy.env` is git ignored. It holds no secrets: only where and how to deploy.

| Variable | Default | Meaning |
|---|---|---|
| `VRAIMO_DEPLOY_HOST` | `vraimo@example.com` | SSH target: `user@host` or a `~/.ssh/config` alias. Must be changed. |
| `VRAIMO_DEPLOY_PATH` | `~/vraimo` | The checkout on the server. `~` is the deploy user's home. |
| `VRAIMO_DEPLOY_RESTART` | `systemctl restart vraimo` | Runs on the server after the build. |
| `VRAIMO_DEPLOY_STATUS` | `systemctl status vraimo` | Runs on the server before and after the deploy. |
| `VRAIMO_DEPLOY_PORT` | `22` | SSH port. |

The file is read with bash `source`. Keep the quotes around values that contain `~` or spaces, so `~` is
expanded on the server, not on your machine.

## 5. Deploy

Make a release first (`/release X.X.X`, see [RELEASE.md](RELEASE.md)): the tag must be pushed to GitHub. Then
in Claude Code:

```
/deploy            # the latest release tag
/deploy 0.6.0      # a given release, e.g. to roll back
```

The skill:

1. Checks that `deploy.env` is filled in, that the tag is on GitHub and that SSH works.
2. Shows the server's current version and status, and stops if its checkout has local changes.
3. Asks for confirmation. The restart cuts off live viewers; running recordings pause briefly and continue.
4. Runs on the server:

   ```
   cd <path> && git fetch --tags origin && git checkout --detach vX.X.X
   npm ci && npm run build
   <restart command>
   ```

5. Checks that the server is on the new tag and that the status command shows it running.

If a step fails before the restart, the server keeps running the old version, but its files have changed: fix
the problem and deploy again (or deploy the previous release) before the server is restarted.

## Troubleshooting

- **`Permission denied (publickey)`**: the key isn't on the server or isn't loaded; see step 2.
- **The restart asks for a password, or fails with `Interactive authentication required`**: no polkit or
  sudoers rule; see step 3.
- **`git fetch` fails on the server**: the server can't reach the repository's remote.
- **`npm ci` fails building `better-sqlite3`**: it comes with ready-made binaries, and `allowScripts` in
  `package.json` turns its build step off. npm versions that don't know `allowScripts` still run the step, which
  needs build tools (`build-essential`, `python3`).
- **The server doesn't start and the log says `GLIBC_2.34' not found`**: the system is too old for the ready-made
  `better-sqlite3` binary. Install the build tools and run `npm run build-release` in
  `node_modules/better-sqlite3`.
