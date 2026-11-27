# 发布签名 / Release signing

自己打包正式版（release）APK 时，需要你自己的签名密钥。仓库里**没有**也**不会有**任何签名密钥。

To build a release APK you need your own signing key. This repository contains no signing key and never will.

## 1. 生成密钥 / Create a key (once)

```
mkdir -p ~/.android-signing && chmod 700 ~/.android-signing
keytool -genkeypair -v -keystore ~/.android-signing/release.jks -storetype PKCS12 \
  -alias release -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Your app name"
chmod 600 ~/.android-signing/release.jks
```

- 设一个长密码，存进你的密码管理器。/ Use a long password and keep it in a password manager.
- 证书内容是公开的，`-dname` 里不要写真名或地址。/ The certificate is public: do not put your real name or address in `-dname`.
- 钥匙丢了就再也发不了能覆盖安装的更新；请离线备份。/ Losing the key means you can never ship an update that installs over the old app; keep an offline backup.

## 2. 告诉 Gradle 钥匙在哪 / Point Gradle at the key

在仓库**外面**建 `~/.android-signing/keystore.properties`（或用环境变量 `UNBUBBLE_SIGNING_PROPERTIES` 指向别处）：

Create `~/.android-signing/keystore.properties` **outside** the repository (or point `UNBUBBLE_SIGNING_PROPERTIES` elsewhere):

```
storeFile=/absolute/path/to/release.jks
storePassword=...
keyAlias=release
keyPassword=...
```

```
chmod 600 ~/.android-signing/keystore.properties
```

- 放在仓库里的密钥或配置会被 Gradle 拒绝；`.gitignore` 也排除了 `*.jks`、`*.keystore`、`keystore.properties`。
  A key or properties file inside the repository is refused by Gradle, and `.gitignore` excludes `*.jks`, `*.keystore` and `keystore.properties`.
- 没有这个文件时，release APK 会以**未签名**的形式生成（`app-lite-release-unsigned.apk`）。
  Without the file the release APK is built **unsigned** (`app-lite-release-unsigned.apk`).

## 3. 打包 / Build

见 / See [`../../BUILDING.md`](../../BUILDING.md)。

## 4. 核对 / Check

```
apksigner verify --print-certs app/build/outputs/apk/release/app-lite-release.apk
```

把证书的 SHA-256 指纹和你自己记下的一致，再发布。/ Compare the certificate SHA-256 with the one you recorded before publishing.
