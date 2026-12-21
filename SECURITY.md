# Segurança e privacidade

A versão 0.1.0 é uma prévia. Se encontrar uma vulnerabilidade, use o [canal privado do GitHub](https://github.com/limaenz/central-app/security/advisories/new). Se o canal estiver indisponível, abra uma issue pedindo contato privado e deixe os detalhes para esse contato.

Descreva a versão, o componente, o impacto e como reproduzir o comportamento com dados fictícios. Exclua tokens, códigos de pareamento, dados de contas, endereços privados, mensagens reais e capturas de abas de trabalho.

## Como os dados circulam

- A extensão usa as abas selecionadas nos domínios do Teams e do Outlook. A autenticação permanece no navegador. A Central não solicita senha da Microsoft, não lê cookies de sessão e não usa o Microsoft Graph. A extensão e o APK não incluem coleta de telemetria.
- A extensão conversa com a ponte local via Native Messaging e socket Unix restrito ao usuário. A API usa HTTP no loopback por padrão e exige TLS para escutar fora dele. No modo Tailscale, o HTTPS pode ser terminado pelo Serve dentro da tailnet.
- A ponte mantém no Fedora um banco SQLite que inclui títulos, prévias, identificadores e eventos recentes. O arquivo está num diretório de estado de acesso restrito. A SQLite do projeto não tem uma camada própria de criptografia. Dispositivos e operações de envio são registrados para autenticação e deduplicação. O texto das respostas não é persistido pela ponte.
- O código de pareamento tem uso único, expira em dez minutos e é invalidado após oito tentativas erradas. A ponte armazena um hash do token do aparelho. O APK protege o token e a referência de uma resposta pendente com Android Keystore. Lista, histórico e rascunhos ficam em memória durante a sessão do APK.
- Use a Central apenas com autorização para esse uso das abas de trabalho e mantenha o endpoint remoto restrito aos aparelhos autorizados. Em caso de perda do telefone, execute `python3 -m bridge revoke-all` na mesma configuração usada ao iniciar a ponte. Isso revoga todos os aparelhos emparelhados.
