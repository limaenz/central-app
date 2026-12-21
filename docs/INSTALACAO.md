# Instalação e pareamento

Use um computador Linux ou Windows com Python 3.11 ou superior e o navegador que você usa para Teams Web e Outlook Web. O telefone precisa de Android 8 ou superior. Uma rede Tailscale configurada nos dois dispositivos simplifica o HTTPS. Uma rede local privada com certificado válido para o endpoint também funciona.

## 1. Prepare os arquivos

Na [página de releases](https://github.com/limaenz/central-app/releases), escolha a versão. Baixe o APK assinado, o ZIP Chromium ou Firefox e o arquivo `SHA256SUMS`. Baixe também o **Source code** da mesma tag e extraia o código no computador. Use os ativos e o código da mesma versão. Para a [versão 0.1.0](https://github.com/limaenz/central-app/releases/tag/v0.1.0), consulte as [instruções da tag](https://github.com/limaenz/central-app/tree/v0.1.0#instalação).

Para verificar todos os downloads numa pasta que contenha o APK, ambos os ZIPs e `SHA256SUMS`, use `sha256sum -c SHA256SUMS` no Linux. Para verificar apenas um ativo, execute `sha256sum ARQUIVO` no Linux ou `Get-FileHash -Algorithm SHA256 ARQUIVO` no PowerShell, e compare com a linha daquele arquivo em `SHA256SUMS`.

Abra o APK no telefone e siga a confirmação de instalação do Android. O APK da release e o APK de desenvolvimento são pacotes distintos. Para compilar a partir do código, siga o [guia de contribuição](../CONTRIBUTING.md).

### Atualização de uma instalação existente

Instale o novo APK oficial sobre o anterior, sem apagar os dados da Central. No Chromium, mantenha a pasta da extensão, substitua os arquivos pela versão nova e use **Recarregar**. Confira o ID e o vínculo das abas. Atualize o código da ponte, refaça o registro do host se o caminho mudou e reinicie o serviço. No Firefox, carregue a versão temporária novamente.

## 2. Prepare a extensão e a ponte

1. Descompacte o ZIP da extensão em uma pasta permanente. No Chrome ou Chromium, abra `chrome://extensions`. No Edge, abra `edge://extensions`. Ative o modo do desenvolvedor, clique em **Carregar sem compactação** e selecione a pasta do `manifest.json`.
2. Consulte o ID em **Identificação para instalação**, no menu da extensão. Na raiz do código da release, registre o host do navegador. Use a opção `--browser` correspondente à instalação.

   **Chrome no Linux**

   ```sh
   python3 -m bridge install-host --browser chrome --extension-id ID_DA_EXTENSAO
   python3 -m bridge serve
   ```

   **Edge no Windows**

   ```powershell
   py -3 -m bridge install-host --browser edge --extension-id ID_DA_EXTENSAO
   py -3 -m bridge serve
   ```

   Use `--browser chromium` para Chromium no Linux. Se o navegador procura Native Messaging em outro diretório, use `--manifest-dir` com esse diretório no Linux. Se o instalador informar que falta permissão de execução, use `chmod u+x bridge/native_host.py` na raiz do código e rode o registro de novo. No Windows, o comando registra o host no perfil do usuário atual.

3. No Firefox, a instalação do pacote é temporária. Em `about:debugging#/runtime/this-firefox`, selecione a instalação de extensão temporária e escolha o `manifest.json` da variante Firefox. No Linux, registre com `python3 -m bridge install-host --browser firefox`. Carregue a extensão de novo após fechar o navegador.
4. No mesmo perfil, abra e autentique as abas do Teams e do Outlook. Abra o menu da extensão em cada aba e pressione **Usar esta aba**. Conceda as permissões solicitadas para as duas origens. Mantenha a ponte em execução e confira no menu se as abas estão vinculadas.

Mantenha o código extraído e a pasta descompactada da extensão nos locais usados no registro. O caminho da pasta pode afetar o ID de uma extensão Chromium carregada sem compactação. Mais detalhes no [guia da extensão](../extension/README.md).

## 3. Pareie pela rede

### Tailscale

1. Instale os clientes oficiais no [Linux](https://tailscale.com/docs/install/linux) ou [Windows](https://tailscale.com/docs/install/windows) e no [Android](https://tailscale.com/docs/install/android). Conecte os dois dispositivos à mesma rede privada do Tailscale. Autorize a VPN no Android quando solicitado.
2. Com a ponte em execução, abra outro terminal no mesmo perfil de usuário e execute `python3 -m bridge setup-tailscale` no Linux ou `py -3 -m bridge setup-tailscale` no Windows. O comando configura o encaminhamento HTTPS privado, verifica a ponte e gera um convite. Se tiver iniciado a ponte com outra porta, passe o mesmo `--port`. Use `--https-port` se precisar selecionar outra porta HTTPS.
3. O Tailscale pode pedir o consentimento para ativar certificados HTTPS. Conclua a etapa no site oficial e rode o comando de novo. Se o Windows pedir um console de administrador para `tailscale serve`, execute nele somente `tailscale serve --bg http://127.0.0.1:8787` (ajuste a porta se necessário). Volte ao perfil normal para executar `py -3 -m bridge setup-tailscale` e gerar o convite. [Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve) · [Referência de comandos](https://tailscale.com/docs/reference/tailscale-cli/serve)
4. No app, escolha **Tailscale** e use **Ler código QR**, **Colar convite** ou **Preencher manualmente**. Uma instalação já pareada oferece **Configurações → Trocar conexão**. Confira o endereço e toque em **Parear e conectar**. O código é de uso único e expira em dez minutos. O QR no terminal requer o pacote Python `qrcode`. Preserve o QR e o convite em canais privados.
5. Confirme **Conectado ao computador** no app e verifique Teams e Outlook separadamente. Remova o cabo de teste USB para confirmar o funcionamento pela rede. Restrinja o acesso ao computador nas regras da sua rede Tailscale. [Controles de acesso do Tailscale](https://tailscale.com/docs/features/access-control)

### Wi-Fi local

Use o IP privado do computador para escutar na rede e um nome que o Android resolva e que corresponda a um certificado aceito pelo aparelho. No Linux, inicie a ponte com o comando abaixo. No Windows, substitua `python3` por `py -3`.

```sh
python3 -m bridge serve --pair --bind IP_PRIVADO_DO_COMPUTADOR --cert CERTIFICADO --key CHAVE
```

No app, escolha **Rede local**. Informe o endereço HTTPS com a porta 8787, se estiver usando a porta padrão, e o código que apareceu no terminal. Mantenha o endpoint restrito à rede privada e aos dispositivos autorizados.

## Uso diário

- **Desconectar** pausa a consulta e os avisos no Android. Em modo Tailscale, a Central também solicita a desconexão do cliente oficial. Isso pode afetar outros apps que usam a mesma VPN. **Conectar** retoma a consulta e pode recuperar os avisos que a ponte registrou na janela de até 24 horas.
- **Pausar extensão** interrompe observação, leitura e envio das abas na extensão. O computador precisa continuar com a ponte e as abas disponíveis para acompanhar atividade enquanto o Android está pausado.
- Toque na seta circular para atualizar a origem selecionada ou ambas em **Todos**. Expanda os detalhes da conexão para ver a última sincronização ou desconectar.
- A lista recente do Teams e os históricos que você abrir ficam disponíveis mesmo ao reiniciar o app sem rede. A Central mostra a prévia identificada quando ainda não recebeu mensagens dessa conversa. A busca dentro do chat usa as mensagens carregadas no celular.
- A cópia local guarda até 200 entradas da lista e até 160 mensagens por conversa, com no máximo 64 históricos e 5 MiB de arquivos no total. O app remove primeiro os históricos gravados há mais tempo. Ele não baixa anexos. A quantidade disponível pode ser menor se o Teams só renderizou uma parte da conversa.
- Por 30 segundos, reabrir um chat recente sem mudança de prévia ou horário usa a cópia em memória. Na volta da conexão ou em caso de falha transitória, a Central tenta atualizar o chat aberto. O envio continua exigindo uma ação sua. A leitura local não precisa da ponte, do navegador nem do foco do computador.
- Receber mensagens inéditas, buscar na origem, carregar páginas ainda não salvas e enviar respostas dependem da sessão conectada. A leitura do histórico não ativa a aba. Atualizar uma origem suspensa manualmente pelo celular pode reativar a aba por um instante.
- Desconectar preserva o histórico. Remover ou substituir o pareamento, detectar uma autorização inválida, sair da conta do Teams ou trocar seu vínculo apaga as cópias locais. A Central só detecta mudanças remotas quando consegue se comunicar com a ponte.
- No Teams, toque na lupa para buscar por autor ou texto nas mensagens carregadas. Use **Carregar anteriores** para ampliar o histórico. A seta flutuante leva às mensagens recentes.
- Ao enviar, aguarde a confirmação do Teams. Se a confirmação não chegar, confira a conversa antes de liberar outro envio. Editar o rascunho durante a espera preserva o novo texto.
- A busca principal consulta itens sincronizados. Quando **Buscar na aba** estiver disponível, ela aciona a busca do site na aba vinculada e retorna os resultados que a extensão consegue verificar. A consulta vai para o serviço de origem e a lista de resultados fica separada dos avisos.
- Abrir um chat ou um e-mail pode alterar seu estado de leitura conforme o serviço e a configuração. No Outlook, a Central limita suas ações à leitura e à busca.

## Solução de problemas

| Sintoma | O que verificar |
| --- | --- |
| A extensão está sem ponte | Confirme que a ponte está rodando no perfil do navegador e confira o ID registrado. Se você mudou o local do código ou da extensão e o registro informar que há um cadastro diferente, faça uma cópia do manifesto local indicado, retire o cadastro antigo desse caminho e registre a instalação atual. |
| A Central está conectada e falta uma origem | Veja o estado e a última atualização da origem no app. Ative a aba se o navegador a congelou ou descartou, confirme a sessão e vincule novamente pelo menu da extensão se necessário. |
| Um convite é recusado | Confira o endereço e gere um novo convite. O código expira, só pode ser usado uma vez e é substituído quando outro é emitido. |
| A conexão HTTPS falha | Confira as portas da ponte e do Serve, o certificado e as regras de acesso. Na rede local, confira também se o nome do computador resolve para o IP alcançável pelo telefone. |
| O app não encontra um item antigo | A busca sincronizada segue o recorte que as abas renderizaram e a janela de retenção da ponte. Use a busca na origem quando a ação estiver disponível para aquela aba. |
| O Teams não confirma um envio | Confira o chat no Teams antes de tentar de novo. Um envio pode ter sido acionado sem que a extensão conseguisse observar a confirmação. |

Para substituir um telefone perdido, revogue todos os pareamentos na ponte e crie um convite novo. Os comandos e os dados envolvidos estão na [política de segurança](../SECURITY.md).
