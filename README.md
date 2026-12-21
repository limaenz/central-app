# Central de Trabalho

A Central reúne no Android os itens disponíveis em duas abas do computador. No Teams, você lê o histórico e responde no chat. No Outlook, você lê e-mails. O login do Microsoft 365 fica nos sites no navegador do computador, e o celular se autentica na ponte local por pareamento.

**Pré-lançamento 0.1.0.** O piloto usa a interface web dos dois serviços e foi verificado com páginas fictícias. Antes de usar em um perfil de trabalho, confirme que seu ambiente permite a extensão e o acesso a partir do aparelho pareado.

## Instalação

### 1. Baixe os arquivos

Na [página da versão 0.1.0](https://github.com/limaenz/central-app/releases/tag/v0.1.0), baixe estes arquivos:

| Arquivo | Uso |
| --- | --- |
| `central-app-v0.1.0.apk` | Instalação manual no Android 8 ou superior |
| `central-app-v0.1.0-chromium.zip` | Extensão para Chromium e Chrome |
| `central-app-v0.1.0-firefox.zip` | Extensão para instalação temporária no Firefox |
| `SHA256SUMS` | Soma de verificação SHA-256 dos arquivos |

Para conferir todos os arquivos, baixe os três pacotes e execute `sha256sum --check SHA256SUMS` na pasta que os contém. Instale o APK pelo gerenciador de arquivos do Android ou com ADB, caso já esteja configurado:

```sh
adb install central-app-v0.1.0.apk
```

### 2. Prepare a extensão e a ponte no Linux

A ponte requer Linux, Python 3.11 ou superior e o código-fonte desta versão. Ela usa apenas a biblioteca padrão do Python e roda como o usuário do navegador.

```sh
git clone --depth 1 --branch v0.1.0 https://github.com/limaenz/central-app.git
cd central-app
```

- **Chromium ou Chrome.** Extraia o ZIP Chromium para uma pasta que pretende manter. Abra `chrome://extensions`, ative o modo de desenvolvedor e clique em **Carregar sem compactação**. Selecione a pasta com `manifest.json`. Copie o ID da extensão e execute `python3 -m bridge install-host --browser chromium --extension-id ID_DA_EXTENSAO`. Para Google Chrome, use `--browser chrome`.
- **Firefox.** Extraia o ZIP Firefox. Abra `about:debugging#/runtime/this-firefox`, escolha **Carregar extensão temporária** e selecione o `manifest.json`. Execute `python3 -m bridge install-host --browser firefox`. A extensão temporária precisa ser carregada novamente após fechar o navegador.

O comando de registro usa os caminhos padrão do navegador. Se a instalação usa outro diretório de dados, informe o diretório `NativeMessagingHosts` ou equivalente com `--manifest-dir`. Em seguida, entre nos sites, abra o menu da Central em cada aba e escolha **Usar esta aba**. Conceda a permissão apenas para a origem da aba. Mantenha o serviço e as abas de trabalho abertos durante o uso. Veja também o [guia da extensão](extension/README.md).

### 3. Conecte e pareie o Android

Escolha um dos transportes:

| Rede | Configuração |
| --- | --- |
| **Tailscale** | Instale e conecte os clientes oficiais no computador e no celular. Inicie a ponte com `python3 -m bridge serve --pair` e publique o endpoint privado com `tailscale serve --bg http://127.0.0.1:8787`. Restrinja o acesso na sua tailnet ao aparelho autorizado. |
| **Wi-Fi local** | Use um nome que o celular consiga resolver e um certificado correspondente aceito pelo Android. Inicie a ponte com `python3 -m bridge serve --pair --bind IP_DO_COMPUTADOR --cert CERTIFICADO --key CHAVE` e use a URL HTTPS, incluindo a porta 8787. Limite o acesso à sua rede privada. |

No APK, informe a URL HTTPS apresentada pelo Tailscale Serve ou a da rede local. No primeiro caso, selecione o modo **Tailscale** e use o endereço terminado em `.ts.net`. Digite o código de oito dígitos impresso no terminal. O código tem uso único e dura dez minutos. Para obter outro, reinicie a ponte com `--pair`. Veja a [documentação do Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve).

**Desconectar** pausa a sincronização e os avisos da Central. No modo Tailscale, também solicita a desconexão do cliente oficial. **Conectar** volta a consultar o computador e recupera os eventos que a ponte observou na janela recente de até 24 horas. Para revogar todos os aparelhos, execute `python3 -m bridge revoke-all`.

## Arquitetura e dados

```text
APK Android ⇄ HTTPS privado ⇄ Ponte Python e SQLite no Linux
                                        ⇅ Native Messaging
                                Extensão ⇄ Abas selecionadas
```

A extensão usa controles e textos apresentados pelas páginas, sem acessar o Microsoft Graph. A ponte guarda títulos, prévias e eventos recentes localmente para atualizar a central. O histórico e o corpo dos e-mails são consultados na aba correspondente. A Central não coleta telemetria. Veja [segurança e privacidade](SECURITY.md) para detalhes de armazenamento e revogação.

## Limites da prévia

- A extensão depende da interface web, das permissões do perfil e das abas autenticadas. Abas minimizadas, descartadas ou com sessão expirada podem interromper a leitura. Mudanças no site podem exigir ajustes nos adaptadores.
- O piloto foi projetado para chats individuais do Teams e itens identificáveis da lista do Outlook. O histórico disponível depende do que o Teams Web consegue mostrar. Abrir o corpo de um e-mail pode marcá-lo como lido conforme a configuração do Outlook.
- Os testes automatizados usam páginas fictícias. O comportamento com caixas corporativas, entrega de avisos com a tela apagada, troca de rede e controle do Tailscale ainda requer validação no aparelho e no navegador que serão usados.

## Desenvolvimento

Consulte o [guia de contribuição](CONTRIBUTING.md) para compilar, testar e executar a integração com Chromium usando um perfil descartável. O código está em [android/](android/), [extension/](extension/) e [bridge/](bridge/).

[Histórico de versões](CHANGELOG.md) · [Apache License 2.0](LICENSE)
