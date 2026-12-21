# Segurança e privacidade

## Como relatar uma vulnerabilidade

Use o [relato privado no GitHub](https://github.com/limaenz/central-app/security/advisories/new). Se o formulário privado estiver indisponível, abra uma [issue](https://github.com/limaenz/central-app/issues) pedindo um canal de contato privado e reserve os detalhes para esse canal. [Como funciona o relato privado no GitHub](https://docs.github.com/en/code-security/security-advisories/guidance-on-reporting-and-writing/privately-reporting-a-security-vulnerability)

Informe a versão afetada, o componente, o impacto e uma forma de reproduzir com dados fictícios. Remova credenciais, tokens, convites e códigos de pareamento, nomes de contas, endereços privados, mensagens reais e imagens de abas de trabalho. Combine a divulgação com os mantenedores pelo canal privado.

## Como os dados circulam

- A extensão usa as abas explicitamente vinculadas nos domínios do Teams e do Outlook. A sessão da Microsoft permanece no navegador. A Central não coleta senhas da Microsoft ou cookies de sessão e não usa Microsoft Graph. O app e a extensão funcionam sem coleta de telemetria.
- A extensão se comunica com a ponte via Native Messaging. No Linux, a comunicação local usa um socket Unix restrito ao usuário. No Windows, usa loopback autenticado pelo perfil. A API escuta em HTTP no loopback por padrão e exige TLS para escutar fora dele. No modo Tailscale, o Serve recebe o HTTPS na rede privada e encaminha para o serviço local.
- A ponte mantém identificadores, títulos, prévias, metadados e avisos em SQLite no diretório de estado do usuário. Itens expiram 24 horas após a última observação e avisos expiram 24 horas após a criação. As impressões de revisões usadas para deduplicação podem durar até 30 dias. O diretório tem acesso restrito ao usuário. O SQLite utilizado pela ponte grava os dados sem uma camada própria de criptografia.
- O corpo e o histórico são consultados sob demanda. O texto de resposta passa pela ponte durante o envio. A ponte guarda o identificador, o estado e uma impressão da tentativa para reconhecer repetições. Trocar o vínculo de uma origem invalida os itens e avisos do vínculo anterior.
- A consulta de busca local fica na Central. A ação **Buscar na aba** envia o termo para o serviço da aba, que pode armazená-lo conforme suas próprias regras. A Central mantém o resultado dessa busca separado da caixa sincronizada.
- O Android usa o Keystore para proteger a credencial de pareamento, a referência de uma tentativa pendente e as visões salvas. Rascunhos e e-mails ficam em memória durante o uso. A lista do Teams e os históricos consultados são comprimidos e criptografados com AES-GCM, com chave do Android Keystore, no diretório privado excluído do backup. O limite de arquivos é de 5 MiB. O app invalida as cópias ao remover ou substituir o pareamento ou detectar revogação, saída da conta ou troca do vínculo do Teams. Durante a desconexão, o conteúdo salvo continua acessível a quem puder abrir o aplicativo no dispositivo. Os avisos exibem contagens de atividade por origem.

## Pareamento e revogação

A ponte guarda hashes do token do aparelho e do código de pareamento. O código expira em dez minutos, é consumido no primeiro pareamento e é invalidado depois de oito tentativas erradas. Um novo código substitui o anterior. Mantenha o convite e o QR em canal privado.

Em caso de perda do aparelho, execute o comando no mesmo perfil de usuário e diretório de estado usados pela ponte. Ele revoga todos os aparelhos pareados. Gere um convite novo para os que devem voltar a acessar.

```sh
python3 -m bridge revoke-all
```

No Windows, use `py -3 -m bridge revoke-all`. Confira as opções de rede privada e HTTPS no [guia de instalação](docs/INSTALACAO.md).
