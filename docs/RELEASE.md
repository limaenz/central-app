# Releases

O projeto usa [Semantic Versioning](https://semver.org/lang/pt-BR/), tags `vX.Y.Z` e [CHANGELOG.md](../CHANGELOG.md). Android incrementa `versionCode` em cada release. A versão da extensão, o `versionName` do Android e a tag devem corresponder. Atualizações do APK assinado usam o mesmo identificador `io.github.limaenz.centralapp` e a mesma chave. Builds de desenvolvimento usam o sufixo `.debug`.

1. Atualize as versões, rode os testes e confirme a CI no commit candidato. Classifique como pré-release quando o comportamento em dispositivos ou sites reais ainda estiver em validação.
2. Com JDK 17, Android SDK 36, Build Tools 36.0.0, Node.js e `zip`, execute `scripts/package-release.sh vX.Y.Z`. Informe o SDK em `CENTRAL_ANDROID_SDK`, o arquivo PKCS#12 em `CENTRAL_SIGNING_KEYSTORE` e o caminho do arquivo com a senha em `CENTRAL_SIGNING_PASSFILE`. O script usa o alias `central-app` por padrão, com substituição opcional por `CENTRAL_SIGNING_ALIAS`.
3. Guarde a chave e seu arquivo de senha em local protegido fora do checkout. Preserve uma cópia em armazenamento seguro do mantenedor. A chave nunca acompanha a release. O script gera o APK alinhado e assinado, os ZIPs das extensões e `SHA256SUMS` em `dist/<tag>/`.
4. Crie uma tag anotada no commit que gerou os quatro artefatos e envie a tag ao GitHub. Crie a release a partir dessa tag, com as notas da versão e os quatro arquivos. Verifique a tag remota, os ativos e os hashes. O usuário pode verificar os downloads com `sha256sum -c SHA256SUMS`.

O GitHub Actions executa a CI. A publicação do APK é feita no GitHub Releases. [Assinatura Android](https://developer.android.com/studio/publish/app-signing)
