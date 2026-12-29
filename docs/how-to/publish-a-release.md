# Publish a release

This guide is for the maintainer. You push a tag, GitHub Actions tests, builds and signs the app, and you check the
draft and publish it.

[Set up](#set-up-once) the key and the repository once. After that, you need only
[Publish a version](#publish-a-version).

## Set up once

You need administrator rights for the repository, JDK 25 for `keytool`, and the [GitHub CLI](https://cli.github.com),
signed in. `devenv shell` provides JDK 25.

The repository must be public. Without a GitHub Enterprise plan, a private repository has no required reviewers, so the
signing key would be used without your approval, and it cannot store attestations.

### Checklist

This is everything that you have to set up on GitHub by hand. The sections below explain how.

- [ ] The repository is public. If it is not, change this under **Settings > General > Danger Zone**.
- [ ] The [environment `release`](#create-the-protected-environment) has you as required reviewer, lets no administrator
      bypass its rules, and accepts only the tags `v*`.
- [ ] The same environment has the secrets `RELEASE_KEYSTORE_BASE64` and `RELEASE_KEYSTORE_PASSWORD` and the variable
      `RELEASE_CERTIFICATE_SHA256`. [Store the key on GitHub](#store-the-key-on-github) explains where they come from.
- [ ] [Two active rulesets](#protect-main-and-the-version-tags) protect `main` and the tags `v*`. The one for `main`
      requires `CI result`.
- [ ] [Actions](#change-the-other-settings) must be pinned to a full-length commit SHA, and workflows get read-only
      access.
- [ ] [Release immutability](#change-the-other-settings) is on.
- [ ] [Private vulnerability reporting](#change-the-other-settings) is on.

Two more things have to be done before the first release: [back up the key](#back-up-the-key), and merge its fingerprint
into [Verify a download](verify-a-download.md#check-who-signed-it).

### Create the protected environment

The environment holds the signing key. A job gets it only from a version tag, and only after you approve.

1. Open **Settings > Environments** in the repository, click **New environment** and name it `release`.
2. Select **Required reviewers** and add yourself. If GitHub does not show this option, stop: the repository is not
   public. Leave **Prevent self-review** off, because nobody else can approve.
3. Deselect **Allow administrators to bypass configured protection rules**.
4. Under **Deployment branches and tags**, choose **Selected branches and tags** and add a rule of the type **Tag** with
   the pattern `v*`. Add no branch.

### Create the signing key

Android identifies the author of an app by this key. Create it once and use it for every release.

1. Use a computer that you trust, and disconnect it from the network.
2. Create a folder outside every checkout and outside folders that are synchronised to other devices:

   ```sh
   mkdir -m 700 "$HOME/ltandroid-key"
   cd "$HOME/ltandroid-key"
   ```

3. Create the key. `keytool` asks for a new password. Use a long random one from your password manager.

   ```sh
   keytool -genkeypair -keystore ltandroid-release.keystore -storetype PKCS12 -alias ltandroid \
       -keyalg RSA -keysize 4096 -validity 10950 -dname "CN=LTAndroid"
   ```

   The name in `-dname` becomes public in every APK. Keep only this one key in the keystore, because the workflow uses
   the key that it finds.

4. Print the fingerprint of the certificate. It is public, so you can write it down anywhere.

   ```sh
   keytool -exportcert -keystore ltandroid-release.keystore -alias ltandroid -file ltandroid-release.der
   sha256sum ltandroid-release.der
   ```

Never add `-storepass` or `-keypass` to these commands. The password would end up in your shell history.

### Back up the key

If you lose the key, no one can update the installed app any more. Android accepts an update only if the same key signed
it. All users would have to uninstall LTAndroid, which deletes their settings and turns the accessibility service off.

1. Copy `ltandroid-release.keystore` to at least two encrypted drives, and keep them in different places.
2. Keep the password in your password manager, not next to the file.
3. Test each copy. `keytool` asks for the password and must list one entry:

   ```sh
   keytool -list -keystore /path/to/the/copy/ltandroid-release.keystore
   ```

The secret on GitHub is not a backup, because GitHub never shows it again.

### Store the key on GitHub

1. Connect to the network again and go to the folder with the key.
2. Store the keystore. The command passes it through a pipe, so it appears neither in the shell history nor on the
   screen.

   ```sh
   base64 <ltandroid-release.keystore |
       gh secret set RELEASE_KEYSTORE_BASE64 --env release --repo clementpoiret/LTAndroid
   ```

3. Store the password. Leave the value out, so that `gh` asks for it.

   ```sh
   gh secret set RELEASE_KEYSTORE_PASSWORD --env release --repo clementpoiret/LTAndroid
   ```

4. Store the fingerprint. This is a variable and not a secret. Paste the 64 characters when `gh` asks for them.

   ```sh
   gh variable set RELEASE_CERTIFICATE_SHA256 --env release --repo clementpoiret/LTAndroid
   ```

   The workflow stops if the certificate of a signed APK does not have this fingerprint.

5. If you do not want to keep the key on this computer, delete the folder after you have tested the backups.
6. Make sure that [Verify a download](verify-a-download.md#check-who-signed-it) shows this fingerprint. Merge a change
   to it before the first release with this key.

### Protect main and the version tags

Open **Settings > Rules > Rulesets** and create two rulesets. Set both to **Active**.

| | Branch ruleset | Tag ruleset |
| :-- | :-- | :-- |
| Target | `main` | `v*` |
| Bypass list | nobody | **Repository admin** |
| Rules | **Restrict deletions**, **Block force pushes**, **Require a pull request before merging** with 0 approvals, **Require status checks to pass** with `CI result` | **Restrict creations**, **Restrict updates**, **Restrict deletions**, **Block force pushes** |

`CI result` fails if any other job of the CI workflow fails, so it is the only check to require. If GitHub does not
offer it yet, let CI run once first.

### Change the other settings

- **Settings > Actions > General:** select **Require actions to be pinned to a full-length commit SHA**. Under
  **Workflow permissions**, choose read-only access.
- **Settings > General > Releases:** select **Enable release immutability**. Nobody can then change the files or the tag
  of a published release.
- **Settings > Advanced Security:** enable **Private vulnerability reporting**. The
  [security policy](../../SECURITY.md) sends people there.

## Publish a version

This example publishes version 0.2.0. The commands need [Jujutsu](https://docs.jj-vcs.dev) (`jj`) 0.48 or later, and a
repository that it shares with Git, because the script in step 4 reads the Git repository. `jj git clone` creates one.

1. Go through the [checks on a phone](test-on-a-phone.md#check-a-release) with the debug build.
2. In `app/build.gradle.kts`, raise `versionCode` by one and set `versionName` to `0.2.0`. Merge the change into `main`.

   For the first release, the file already has `versionCode` 1 and `versionName` 0.1.0.

3. Wait until CI has passed on `main`.
4. Go to the newest commit of `main`, and check that it can be released:

   ```sh
   jj git fetch
   jj new main@origin
   scripts/check-release-tag.sh v0.2.0
   ```

   The script compares the tag with `versionName`, compares `versionCode` with earlier releases, and makes sure that the
   commit is on `main`.

5. Create the tag and push it. This starts the release workflow.

   ```sh
   jj tag set v0.2.0 -r main@origin
   jj git push --tag v0.2.0
   ```

6. Open the run of the **Release** workflow under **Actions**. After the tests and the build, it waits for you. Check
   that the run belongs to your tag and your commit. Then click **Review deployments**, select `release`, and click
   **Approve and deploy**.
7. When the run has ended, download the draft into an empty folder:

   ```sh
   cd "$(mktemp -d)"
   gh release download v0.2.0 --repo clementpoiret/LTAndroid
   ```

   It contains `LTAndroid-0.2.0.apk`, `SHA256SUMS` and `LTAndroid-0.2.0-mapping.txt`. The mapping file translates stack
   traces of the minified app back to the names in the source.

8. Go through [Verify a download](verify-a-download.md) with these files, as a user would. On NixOS, start `apksigner`
   with `bash "$ANDROID_HOME/build-tools/37.0.0/apksigner"`.
9. Install the APK on a phone:

   ```sh
   adb install LTAndroid-0.2.0.apk
   ```

   If the phone has the previous release, the update must keep the settings and leave the accessibility service on. Then
   go through the checks for the signed release at the end of [Check a release](test-on-a-phone.md#check-a-release).

10. Open the draft under **Releases**. GitHub has filled in the list of changes. Edit it so that users understand it.
11. Click **Publish release**. With release immutability, you cannot change the files or reuse the tag afterwards.

## If a run fails

| Problem | What to do |
| :-- | :-- |
| **Check the tag** fails | Read the message, [remove the tag](#remove-a-tag), correct the version and tag again. |
| The emulator does not start, or a download fails | Click **Re-run jobs > Re-run failed jobs**. |
| A test fails every time | [Remove the tag](#remove-a-tag), correct the code on `main` and tag again. |
| "The release environment has no secret" or "no variable" | [Store the value](#store-the-key-on-github), then re-run the failed job. |
| "The certificate is …, but …" | The key on GitHub is not the one with the stored fingerprint. Find out why before you change either. |
| A file name is followed by `FAILED` | Another job has replaced the file. Do not re-run the job, and publish nothing from this run. Find out which job it was. |
| "v0.2.0 is now at …, but this run built …" | The tag has moved since this run started. Do not re-run it. Use the run of the new tag. |
| **Attest the APK and draft the release** fails for another reason | Delete the draft if there is one, then re-run the failed job. |
| You find a mistake in the draft | Delete the draft, [remove the tag](#remove-a-tag), correct the code on `main` and tag again. |
| You find a mistake after publishing | Publish a new version with a higher `versionCode`. |

### Remove a tag

Do this only while the release is not published. First open the run of the **Release** workflow for this tag. If it is
still running or waits for your approval, click **Cancel workflow**. Do not re-run it after you have created the tag
again.

```sh
jj tag delete v0.2.0
jj git push --tag v0.2.0
```

## If somebody else may have the key

Whoever has the key and its password can sign an APK that Android installs as an update of LTAndroid. You cannot revoke
the key.

1. Delete both secrets from the `release` environment.
2. Publish a security advisory that tells users to install nothing that this key signed after the date of the leak.
3. Create a new key, store it as described above, and publish a new version.
4. Tell users to [export their settings](move-settings-to-another-phone.md), uninstall LTAndroid, and install the new
   version.
