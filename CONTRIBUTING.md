# Como contribuir

O [repositório de issues](https://github.com/limaenz/central-app/issues) recebe relatos de bugs e melhorias em português ou inglês. Antes de abrir uma issue, confira se já existe um relato. Inclua a versão dos componentes envolvidos, o ambiente, os passos e o resultado esperado. Para propor uma mudança, descreva quem se beneficia dela e qual comportamento seria observável.

Use exemplos fictícios ou reproduções sem identificação. Relatos de vulnerabilidade ou exposição de dados seguem a [política de segurança](SECURITY.md). As interações no projeto seguem o [código de conduta](CODE_OF_CONDUCT.md).

## Prepare o ambiente

| Componente | Requisitos |
| --- | --- |
| Ponte | Python 3.11 ou superior. A ponte usa a biblioteca padrão. |
| Extensão | Node.js 24 e Chromium instalado pelo Playwright para os testes. |
| APK | JDK 17, SDK Android com plataforma 36 e ferramentas de compilação. |

Na raiz do repositório:

```sh
python3 -m unittest discover -s tests -v
(cd extension && npm ci && npx playwright install chromium && npm test)
PLAYWRIGHT_MODULE="$PWD/extension/node_modules/playwright" node tests/browser_integration.cjs
(cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug)
```

Para medir a sincronização, adicione `CENTRAL_BENCH_ROUNDS=50` antes de `PLAYWRIGHT_MODULE` no comando de integração. O teste aceita de 1 a 200 rodadas por origem e imprime mediana, percentil 95 e máximo em milissegundos. O intervalo vai da alteração da prévia na aba em segundo plano até a leitura do novo valor na API local. A entrega pelos serviços de e-mail e chat e a renderização no Android exigem medições separadas.

Os testes da ponte também procuram credenciais, pastas pessoais e e-mails nos arquivos versionados e nos novos. Guarde anotações locais em `notes/`, que o Git ignora.

Num Linux sem dependências do Chromium, execute `npx playwright install --with-deps chromium` na pasta `extension/`. O teste integrado sobe uma ponte temporária, inicia um perfil descartável do Chromium e usa páginas fictícias no loopback. No Windows, execute `py -3 -m unittest discover -s tests -v` para a ponte e abra a pasta `android/` no Android Studio para compilar o APK.

O APK de desenvolvimento fica em `android/app/build/outputs/apk/debug/app-debug.apk`. A extensão é empacotada em um diretório novo fora de `extension/`.

```sh
node extension/build-package.mjs chromium /tmp/central-chromium
node extension/build-package.mjs firefox /tmp/central-firefox
```

Consulte o [guia de instalação](docs/INSTALACAO.md) para registrar o host e parear um aparelho. Confira a [arquitetura](docs/ARQUITETURA.md) para saber onde alterar cada componente.

## Abra um pull request

1. Abra uma branch a partir da base atual e inclua apenas as alterações do objetivo.
2. Descreva o comportamento novo e como foi verificado. Informe testes automatizados e testes manuais realizados, com a cobertura de cada um.
3. Para mudanças de adaptador, amplie uma página fictícia sempre que ela puder reproduzir o caso. Preserve a leitura exclusiva do Outlook, a verificação do destino no Teams, o vínculo da aba e a proteção contra reenvio.
4. Revise a descrição, o diff e qualquer anexo. Use valores fictícios em logs, trechos de DOM, URLs, estados do navegador e imagens.

O [guia de releases](docs/RELEASE.md) descreve versão, assinatura e publicação. As contribuições são aceitas sob a [Apache License 2.0](LICENSE).
