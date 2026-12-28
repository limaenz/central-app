# Releases

Alinhe a tag `vX.Y.Z`, o `versionName` do Android e `version` em `extension/manifest.json`, `extension/package.json` e `extension/package-lock.json`. Atualize os links de download nas duas versões do README. Incremente o `versionCode` e atualize o histórico. A distribuição usa o identificador `io.github.limaenz.centralapp`. O build de desenvolvimento usa o sufixo `.debug`. [Semantic Versioning](https://semver.org/lang/pt-BR/) · [Histórico de versões](../CHANGELOG.md)

## Preparar o commit

Execute `scripts/package-release.sh --check vX.Y.Z` para verificar as versões e reproduzir cada ZIP duas vezes. A CI usa esse comando, testa a ponte no Linux e no Windows e compila e analisa o Android. A CI roda no commit e na tag com permissões de leitura. Registre o resultado dos testes em dispositivos reais e use pré-release enquanto o comportamento nas integrações estiver em validação.

## Empacotar e assinar

Use Linux, Git, JDK 17, Android SDK 36, Build Tools 36.0.0, Node.js e Python 3. Abra o checkout no commit aprovado, crie a tag anotada local e execute o script.

```sh
tag=vX.Y.Z
commit=$(git rev-parse HEAD)
git tag -a "$tag" -m "Central App $tag" "$commit"
scripts/package-release.sh "$tag"
```

Defina no ambiente os seguintes caminhos absolutos antes de executar o empacotamento.

| Variável | Valor |
| --- | --- |
| `CENTRAL_ANDROID_SDK` | Diretório do SDK Android |
| `CENTRAL_SIGNING_KEYSTORE` | Arquivo PKCS#12 original da distribuição |
| `CENTRAL_SIGNING_PASSFILE` | Arquivo protegido com a senha |
| `CENTRAL_SIGNING_ALIAS` | Alias opcional, com padrão `central-app` |

Guarde a chave e a senha fora do checkout, com acesso restrito e cópia protegida. O mantenedor assina localmente. O script compila a árvore arquivada do commit indicado pela tag e confere a versão e o código do APK, o alinhamento e a assinatura. Os ZIPs usam ordem, permissões e horários fixos, com reprodução verificada no mesmo ambiente de empacotamento. [Assinatura do Android](https://developer.android.com/studio/publish/app-signing) · [Referência do apksigner](https://developer.android.com/tools/apksigner)

O certificado público do APK distribuído desde a v0.1.0 tem SHA-256 `8e87a92f8076c0ad197865d77676518e44c75c1178314a8e1295cfab5381d2ed`. Com o identificador oficial, o script exige esse certificado para que instalações anteriores do APK oficial aceitem a atualização. [APK original no GitHub Releases](https://github.com/limaenz/central-app/releases/tag/v0.1.0)

O APK oficial e a variante local `optimized` usam as mesmas regras R8. Apenas o APK de distribuição recebe a assinatura oficial. O script guarda o mapeamento R8 em `artifacts/mapping/<tag>/<commit>/mapping.txt` para investigar falhas da versão publicada. Esse arquivo fica fora dos downloads.

### Versão própria

Um fork precisa de identificador e chave próprios. Assim o Android instala os dois aplicativos lado a lado. Defina também as variáveis abaixo.

| Variável | Valor |
| --- | --- |
| `CENTRAL_APPLICATION_ID` | Identificador do seu app, como `org.example.central` |
| `CENTRAL_SIGNING_CERTIFICATE` | SHA-256 do seu certificado. Opcional na primeira versão, quando o script mostra o valor para você guardar |

Para compilar sem o script, use `./gradlew :app:assembleDebug -Pcentral.applicationId=org.example.central`.

Os cinco arquivos ficam em `dist/<tag>/`.

- `central-app-<tag>.apk`
- `central-app-<tag>-chromium.zip`
- `central-app-<tag>-firefox.zip`
- `central-app-<tag>-bridge.zip`
- `SHA256SUMS`

## Verificar e publicar

Envie a tag anotada ao GitHub, confira o commit apontado pelo servidor e confirme a CI desse commit. Aponte `notes_file` para um arquivo com o SHA e as notas da versão.

```sh
git push origin "refs/tags/$tag"
test "$(git ls-remote origin "refs/tags/$tag^{}" | cut -f1)" = "$commit"
gh release create "$tag" --verify-tag --draft --title "Central App $tag" \
  --notes-file "$notes_file" \
  "dist/$tag/central-app-$tag.apk" "dist/$tag/central-app-$tag-chromium.zip" \
  "dist/$tag/central-app-$tag-firefox.zip" "dist/$tag/central-app-$tag-bridge.zip" "dist/$tag/SHA256SUMS"
```

Inclua `--prerelease` na criação apenas para uma versão de pré-lançamento. Ao publicar uma versão estável, marque-a como a versão mais recente.

Confirme os cinco arquivos da release e compare uma cópia dos ativos com o manifesto local.

```sh
verification=$(mktemp -d)
gh release download "$tag" --dir "$verification"
cmp "dist/$tag/SHA256SUMS" "$verification/SHA256SUMS"
(cd "$verification" && sha256sum -c SHA256SUMS)
```

Publique o rascunho com `gh release edit "$tag" --draft=false` e repita a verificação dos ativos publicados.

Ao instalar uma atualização no Android, confira os hashes com `sha256sum -c SHA256SUMS`. O Android também verifica a assinatura antes de aplicar a atualização. [Assinatura do Android](https://developer.android.com/studio/publish/app-signing)
