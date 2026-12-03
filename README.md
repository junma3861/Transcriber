# Transcriber

Offline-capable Chinese speech transcription workspace with encrypted local persistence and encrypted `.trb.enc` export.

## Bluetooth File Transfer

### How It Works

Transcriber does not implement raw `BluetoothSocket` or GATT networking directly and does not request `BLUETOOTH_*` permissions in `app/src/main/AndroidManifest.xml`. Instead, it delegates file transfer to Android's system Bluetooth share service via `ACTION_SEND` and `FileProvider`:

1. **Encrypted Export Creation:** Tapping **蓝牙发送** in `TranscriberScreen` triggers `TranscriberViewModel.prepareEncryptedExportFile()`, which reads your passphrase from `PassphraseStore`, saves the current workspace, and calls `WorkspaceRepository.createEncryptedExportFile()` to write `transcript_yyyyMMdd_HHmmss.trb.enc` under `files/exports/` (keeping up to the 5 most recent exports).
2. **FileProvider URI:** `BluetoothShareHelper.getShareUri()` exposes the `.trb.enc` file via a temporary `content://` URI configured in `app/src/main/res/xml/file_paths.xml` (`${applicationId}.fileprovider`).
3. **System Bluetooth Share Intent:** `BluetoothShareHelper.shareEncryptedFileViaBluetooth()` builds an `Intent(Intent.ACTION_SEND)` with MIME type `application/octet-stream` and `FLAG_GRANT_READ_URI_PERMISSION`, then queries `PackageManager` (enabled by `<queries>` in `AndroidManifest.xml`) for a system Bluetooth share package (`com.android.bluetooth`, `com.google.android.bluetooth`, or another package containing `"bluetooth"`):
   - If found, it launches Android's system Bluetooth share UI directly.
   - If not found or blocked, it falls back to Android's standard share sheet (`Intent.createChooser`).

### Transferring to a Connected Laptop

Even when your phone and laptop are paired and connected over Bluetooth:

- **Transfers are manual, not automatic syncs:** Auto-saving the workspace does not push anything over Bluetooth. You must tap **蓝牙发送** on the phone and select your laptop in the system Bluetooth picker. Android then pushes the `.trb.enc` file using Bluetooth **OPP (Object Push Profile)**.
- **Your laptop must be listening for incoming Bluetooth files:**
  - **macOS:** Enable **System Settings → General → Sharing → Bluetooth Sharing** and configure the destination folder and accept behavior. *(Note: Depending on macOS/Android versions, macOS–Android Bluetooth OPP may not always succeed; if it fails or is unavailable, use the fallback share sheet or USB/file export.)*
  - **Windows:** Click the Bluetooth icon in the system tray → **Receive a File** before sending from the phone.
  - **Linux:** Ensure an OBEX receiver (such as `obexd` or Blueman's Bluetooth file receiver) is running.
- Unless your laptop is configured to auto-accept files from paired devices, confirm the incoming transfer prompt on the laptop to save the `.trb.enc` file.

---

## Decrypting `.trb.enc` Files on a Laptop

### Encryption Format

`WorkspaceCrypto.encrypt()` writes `.trb.enc` files as UTF-8 JSON (`"format": "transcribber-v1"`):

- **KDF:** `PBKDF2WithHmacSHA256`, `100000` iterations, 16-byte random `salt` (Base64), UTF-8 passphrase bytes → 32-byte key
- **Cipher:** `AES-256-GCM` (`AES/GCM/NoPadding`), 12-byte random `iv` (Base64), 128-bit authentication tag, Base64 `ciphertext`

### Python Decryption Steps

You can also view and copy this script directly inside the app by tapping the laptop icon (**电脑解密说明**) in the top bar.

1. Install the `cryptography` package on your laptop:

   ```bash
   pip install cryptography
   ```

2. Save the following script as `decrypt.py`:

   ```python
   import base64, getpass, json, sys
   from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC
   from cryptography.hazmat.primitives import hashes
   from cryptography.hazmat.primitives.ciphers.aead import AESGCM

   data = json.load(open(sys.argv[1], "r", encoding="utf-8"))
   pw = getpass.getpass("Passphrase: ").encode("utf-8")
   kdf = PBKDF2HMAC(
       algorithm=hashes.SHA256(),
       length=32,
       salt=base64.b64decode(data["salt"]),
       iterations=data["iterations"],
   )
   key = kdf.derive(pw)
   plain = AESGCM(key).decrypt(
       base64.b64decode(data["iv"]),
       base64.b64decode(data["ciphertext"]),
       None,
   )
   print(plain.decode("utf-8"))
   ```

3. Run the script on the transferred file and enter the passphrase configured in the app:

   ```bash
   python3 decrypt.py transcript_xxxx.trb.enc
   ```

   To save the decrypted UTF-8 text to a file:

   ```bash
   python3 decrypt.py transcript_xxxx.trb.enc > transcript.txt
   ```
