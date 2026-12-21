# Histórico de versões

## 0.3.0 — 2026-12-21

- Conversas do Teams com balões escuros, horários, separadores por dia e agrupamento por autor. A seta flutuante volta às mensagens recentes.
- A busca no chat destaca o resultado no histórico carregado. Use as setas para navegar entre as ocorrências. Fechar a busca restaura a posição de leitura.
- A confirmação de envio preserva o rascunho editado enquanto a resposta estava pendente. O botão mostra o andamento e a confirmação do Teams.
- A caixa de entrada mantém a paginação ao voltar de uma conversa. Há um atalho para itens não lidos e um painel compacto quando as duas origens estão prontas.
- Atualização do ícone, do pareamento e do menu da extensão com o tema Vantablack. O APK de distribuição usa otimização R8.

## 0.2.1 — 2026-12-21

- O histórico do Teams abre na última mensagem. As mensagens aparecem da mais antiga à mais recente, com a opção de carregar mensagens anteriores no topo.
- As listas de conversas e e-mails continuam da atividade mais recente à mais antiga.

## 0.2.0 — Pré-lançamento

- Lista por recência com datas confirmadas, remetente, assunto e prévia do Outlook, além do histórico paginado do Teams.
- Busca local por trecho e sem distinção de acentos, filtros combinados e visões salvas. Busca sob demanda nas abas autenticadas do Teams e do Outlook, inclusive com a janela do navegador em segundo plano. O Teams retorna prévias da seção Mensagens.
- Atualização manual da origem selecionada ou das duas abas quando **Todas** estiver selecionado.
- Monitoramento da atualização por origem e avisos vinculados ao item com chegada confirmada. Descobertas de histórico e enriquecimento de metadados ficam fora dos avisos de chegada.
- Pareamento por QR Code, ajustes na configuração do Tailscale, suporte experimental à ponte no Windows e interface Android em português, inglês e espanhol com tema Vantablack.

## 0.1.0 — Pré-lançamento

- Central nativa para Android com filtros de origem, histórico e respostas no Teams, leitura do Outlook e notificações.
- Pausa persistente no Android, controle de conexão via cliente Tailscale já configurado e recuperação dos eventos recentes observados pela ponte.
- Ponte local Linux com pareamento de uso único, API privada, Native Messaging e proteção contra reenvio da mesma resposta.
- Extensão Chromium e variante para instalação temporária no Firefox.
- Testes da ponte, do APK e dos adaptadores com páginas fictícias. A integração Chromium usa o host Native Messaging e a API local.

A compatibilidade com as interfaces de trabalho, o histórico disponível e a entrega das notificações variam conforme o navegador, a sessão e o aparelho. Consulte a [compatibilidade](README.md#compatibilidade).
