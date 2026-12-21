# Central do Teams e do Outlook no Android

Um APK nativo acompanha os dois serviços que já estão abertos no navegador do Fedora. **Teams** recebe mensagens e envia respostas no chat. **Outlook** mostra avisos, remetente, assunto e e-mail para leitura. No celular, você pareia o app com o Fedora e usa uma interface de conversa e leitura. A sessão corporativa é a do navegador.

## No celular

- **Central.** Uma lista recente com os filtros **Todos · Teams · Outlook** e o botão **Conectar ao Fedora** ou **Desconectar** no topo. Cada linha identifica a origem, o chat ou assunto, o horário e uma prévia curta. Ao voltar de um item, a lista mantém a posição.
- **Teams.** Tocar no aviso abre a conversa no APK, com mensagens recebidas e enviadas, autores, horários e campo para digitar. A tela começa nas mensagens recentes. Rolar para cima carrega mensagens anteriores em blocos, mantendo a posição da leitura. A extensão pede mais histórico na própria interface do Teams Web e devolve o que a aba conseguir carregar. O APK indica quando o histórico disponível acabou ou quando a conexão é necessária para continuar. **Enviar** entrega a resposta ao chat selecionado pela aba do Teams no computador. Mostrar **Enviada** após a confirmação na página. Se a conexão cair durante o envio, manter **Envio a confirmar** até verificar o resultado.
- **Outlook.** Tocar no aviso abre um leitor com remetente, assunto e texto. O app oferece leitura de novas mensagens da Caixa de Entrada. Abrir o texto completo pela aba pode marcar o e-mail como lido conforme o comportamento configurado no Outlook.
- **Tela bloqueada.** Exibir um aviso genérico de nova atividade. Ao tocar e desbloquear, abrir o item correspondente no APK. [Notificações nativas do Android](https://developer.android.com/develop/ui/compose/notifications/create-notification)

## Login e pareamento

Manter o login corporativo no navegador do Fedora e parear o APK com um código de uso único. Se o Teams ou Outlook pedir autenticação novamente, a central indica qual sessão expirou, e você entra pelo próprio site no Fedora. Um login Microsoft no celular autentica o usuário, mas por si só não dá a um APK acesso às mensagens. Cadastrar a senha corporativa diretamente no app é desnecessário nesse desenho, e a Microsoft desaconselha fluxos que coletam essa senha e não comportam MFA. [Orientação da Microsoft sobre credenciais e MFA](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth-ropc)

## Conectar e desconectar

**Primeira escolha.** Usar o cliente Tailscale oficial nos dois aparelhos e fazer a configuração inicial uma vez. O botão na central solicita ao cliente Android que inicie ou encerre a VPN. O app confirma a conexão testando a comunicação autenticada com o Fedora. A troca de estado depende da versão instalada e deve ser validada no aparelho. O botão opera no Tailscale do perfil e sua desconexão também afeta aplicativos que estejam usando esse túnel. Se o requisito for distribuir um único APK com a VPN embutida, o projeto WireGuard oferece uma biblioteca oficial de túnel para Android. Essa opção exige configurar um endpoint VPN alcançável. [Comandos externos do Tailscale Android](https://github.com/tailscale/tailscale-android/blob/main/android/src/main/java/com/tailscale/ipn/IPNReceiver.java) · [Histórico de correções dos comandos](https://github.com/tailscale/tailscale/issues/14148) · [Biblioteca WireGuard](https://www.wireguard.com/embedding/)

| Ação ou estado | Comportamento |
| --- | --- |
| **Desconectar** | Pausa a sincronização e os novos avisos imediatamente, inclusive no Wi-Fi. Interrompe o transporte do app e solicita o encerramento da VPN. Enquanto o encerramento estiver pendente ou falhar, a central permanece pausada e informa o estado da VPN separadamente. A pausa persiste se o app for reaberto. A última lista sincronizada pode ser consultada com indicação de que está desatualizada. Uma resposta ainda não enviada fica como rascunho. |
| **Desconectado** | O Fedora continua acompanhando as abas enquanto estiver ligado e autenticado, sem enviar novos avisos ao telefone. O serviço mantém um registro curto de itens recentes, condicionado à política de retenção. |
| **Conectar ao Fedora** | Solicita a VPN e indica **Conectando** até alcançar o computador. Depois atualiza a lista e importa o que apareceu após a última sincronização bem-sucedida dentro da janela recente. Sugestão inicial de janela de recuperação de até 24 horas. |
| **Retorno após pausa** | Novos itens entram na lista com horário e estado de leitura. A central emite um único resumo, por exemplo **3 mensagens do Teams e 2 e-mails desde a última conexão**. A partir daí, o app volta a avisar conforme o Fedora detectar novos itens e o Android entregar a notificação. |
| **Fedora indisponível ou sessão expirada** | Mostra a condição específica e a última sincronização. Um túnel ativo não é confirmação de que os sites estão acessíveis. Ao restabelecer a sessão, reconciliar o que estiver visível nas listas e sinalizar quando a recuperação estiver incompleta. |

O Fedora registra um cursor por aparelho. Repetir uma reconexão ou trocar de Wi-Fi para rede móvel retoma a partir do último cursor gravado, com deduplicação por identificador de origem quando disponível. O APK separa a intenção explícita de desconectar de uma queda de rede: a queda pode reconectar, enquanto a pausa aguarda um novo toque em **Conectar**. Uma resposta que já estava em processamento ao desconectar é conferida quando a conexão volta, sem reenvio automático. O Android permite um serviço de VPN ativo por usuário ou perfil. Uma VPN corporativa obrigatória no mesmo perfil precisa ser considerada antes de instalar o túnel. [VPN no Android](https://developer.android.com/develop/connectivity/vpn)

## Como o APK conversa com o Fedora

```text
Android ── HTTPS pela rede privada ── Serviço local no Fedora
                                               ↕ Native Messaging
                                        Extensão do navegador
                                           ↙            ↘
                                 Teams: ler e enviar   Outlook: ler
```

**Extensão.** Usar WebExtensions, com acesso restrito aos domínios efetivamente usados pelas duas abas no perfil de trabalho e pareamento explícito com o serviço. A extensão lê apenas a interface que o navegador renderiza. Para executar uma resposta, usa o compositor e o botão de envio da própria página do Teams. Cookies, tokens do Microsoft 365 e chamadas a APIs internas ficam fora da integração. O mecanismo Native Messaging liga a extensão ao programa instalado no Fedora. Confirmar o navegador exato e se a empresa permite instalar a extensão no perfil de trabalho. [Content scripts](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/Content_scripts) · [Permissões por domínio](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/manifest.json/optional_host_permissions) · [Native Messaging](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/Native_messaging)

**Alertas.** No teste inicial, usar os itens novos e identificáveis nas listas renderizadas do Teams e Outlook como fonte. Se o navegador não atualizar uma aba minimizada ou o aplicativo só exibir parte da lista, medir a cobertura antes de afirmar que todos os avisos chegam. O Fedora precisa estar ligado, com o navegador aberto e as abas autenticadas. Uma aba congelada, descartada ou com sessão expirada exige recuperação antes de voltar a sincronizar. [Ciclo de vida das abas no Chromium](https://developer.chrome.com/docs/web-platform/page-lifecycle-api)

**Resposta do Teams.** O APK envia um texto, o identificador da conversa escolhida e o identificador da operação. A extensão confirma que a aba é a do Teams e que o chat aberto é o mesmo antes de preencher e enviar. A página precisa exibir uma confirmação verificável no próprio chat para o serviço marcar sucesso. Nome de exibição igual ou destino ambíguo deixa o rascunho pendente. Uma ação com resultado incerto nunca é repetida automaticamente. Se a página mudar, o envio fica indisponível até ajustar e testar o fluxo novamente.

**Leitura do Outlook.** A ponte do Outlook aceita apenas operações de leitura. O serviço lista os itens e abre o e-mail selecionado para o APK exibir o texto e os metadados.

**Rede e APK.** App em Kotlin e Jetpack Compose, APK assinado para instalação direta. API privada com HTTPS, acesso restrito ao aparelho emparelhado e credencial revogável no Fedora. Testar as notificações com a tela bloqueada e o telefone em repouso, além da recuperação pela rede móvel, antes de prometer latência de entrega. [Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve) · [Doze no Android](https://developer.android.com/training/monitoring-device-state/doze-standby)

## Primeiro piloto

1. Com páginas e mensagens fictícias, provar o pareamento, o alerta que abre o item correto, a leitura de um e-mail e o envio em um chat. Testar também dois chats com nomes iguais e uma perda de conexão durante o envio.
2. Com autorização para instalar a extensão no navegador e usar conteúdo no aparelho pessoal, validar um chat de teste no Teams Web. Receber o aviso, carregar mensagens anteriores, responder no APK e conferir a nova mensagem no chat certo. Fazer a primeira validação com a aba ativa e repetir com ela minimizada.
3. Validar um e-mail de teste do Outlook Web. Conferir aviso, remetente, assunto e texto no APK e observar o efeito da abertura sobre o estado lido no Outlook.
4. Desconectar no APK, gerar eventos fictícios dos dois serviços e confirmar silêncio inclusive no Wi-Fi. Reconectar pelo botão, confirmar a VPN e a recuperação dos itens recentes com um único resumo. Repetir, trocar de rede e verificar ausência de duplicatas. Testar também com o telefone bloqueado, o Fedora desligado e a sessão do navegador expirada.

O piloto usa chat individual no Teams e Caixa de Entrada do Outlook. Favoritos, canais do Teams, anexos, pesquisa e resposta direta pela notificação podem ser avaliados depois do fluxo principal. O funcionamento com as duas páginas corporativas depende da primeira prova no navegador, pois cada interface pode mudar separadamente.
