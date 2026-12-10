# Melhor Jogador de Xadrez v5

Overlay para Android que lê o tabuleiro (chess.com e lichess) e desenha setas com os melhores lances do Stockfish 17.1
(laranja = melhor, azul = 2º, roxo = 3º), com avaliação, % de vitória, profundidade e continuação.
Use apenas em partidas contra bots, treino ou análise.

## Compilar na nuvem (sem PC)
1. Crie um repositório no GitHub e envie esta pasta inteira (inclui `.github/workflows/build.yml`).
2. Aba **Actions** > *Build APK*. A 1ª vez leva ~10 min (compila o Stockfish); as próximas ~2 min (cache).
3. Baixe o artefato **MelhorJogadorDeXadrez-v5-apk**, extraia o `app-release.apk` e instale.

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:8085d44ae44b4f2ee7e67f5d056f99c19f4bab10cec286f514d474ef3f44a893 -->

## Análise mais profunda

Na tela inicial, selecione **Profundo** antes de abrir o navegador ou iniciar a sobreposição.
O Stockfish analisa cada posição por até 60 segundos, mantendo as sugestões atualizadas enquanto
pensa. Use **1 seta** para concentrar a busca na melhor linha. O modo consome mais bateria,
pode aquecer o aparelho e exige tempo suficiente no relógio da partida.

No navegador, **Auto** espera o resultado final da busca antes de jogar. Em modos mais rápidos,
a busca ainda pode terminar antes quando a sugestão se estabiliza. Observe o relógio: o app não
ajusta automaticamente o tempo de busca ao tempo restante. A força varia com a posição, o aparelho
e o tempo disponível; nenhuma configuração garante vitória.

## Novidades da v5


<!-- /coderabbit-ai-generated:v1 -->

- **Casas pintadas**: a casa de origem e a de destino do melhor lance ficam coloridas, além da seta.
- **Painel de texto à escolha** (botão no app): Completo, Compacto (só o melhor lance + previsão) ou Sem painel (só setas).
- **Pausar / Retomar** direto na notificação: esconde tudo e o motor descansa, sem precisar parar o app.
- Tudo da v0.6 (setas fixas, motor que reinicia sozinho, reconectar a transmissão) e da v0.5 (sem piscar) continua.
- Importante: o APK de cada build vem com uma assinatura de teste diferente; se o Android disser que não dá para atualizar, **desinstale o app antigo** antes de instalar (a calibração será refeita).

## Novidades da v0.6: setas fixas e sem desconectar
- As setas **ficam na tela** até a posição mudar de verdade: falhas passageiras de leitura não apagam mais a sugestão.
- Se o motor (Stockfish) cair, ele **reinicia sozinho** (até 8 vezes) e refaz a análise sem apagar as setas.
- Se o Android encerrar a transmissão de tela, aparece uma notificação **"Toque para reconectar"**.
- Modo Máximo usa um pouco menos de memória (hash 128 MB, até 5 threads) para o Android não matar o motor.

## Novidades da v0.5: sem piscar
- Com seta na tela o app **não esconde mais a seta a cada ciclo**: ele só confere se o tabuleiro (fora das setas) mudou e, se mudou, esconde a seta por um instante para reler. Uma releitura de segurança roda a cada ~8 s.
- O painel/setas só atualizam de forma calma: lance novo aparece em até ~0,7 s, e só o texto (profundidade, %) muda a cada ~1,8 s.
- Se a transmissão de tela for encerrada pelo Android, o app avisa com uma mensagem.
- Na janela do Android que pede permissão de gravar a tela, escolha **"Tela inteira"** (não "Um app").

## Novidades da v0.4: previsão e confiança
- **Seta vermelha = previsão do adversário.** Na sua vez mostra a resposta que ele deve dar ao seu melhor lance ("Prevê: e7e5 (depois: g1f3)"). Na vez dele mostra o lance que ele deve jogar e já indica a sua resposta.
- Enquanto o adversário pensa, o motor analisa a posição dele (pondering): se ele jogar o lance previsto, a sua sugestão sai quase instantânea.
- **Confiança do melhor lance** no painel: baixa / média / alta (quantas profundidades seguidas o motor manteve o mesmo lance).

## O que mudou na v0.2
**Menos lag**
- Captura de tela em resolução reduzida (540/720/1080 px conforme o modo) e um único Bitmap reaproveitado (sem alocar ~20 MB por ciclo).
- O tabuleiro é localizado uma vez e guardado; nos ciclos seguintes só se lê a região dele, e se os pixels não mudaram nada é recalculado.
- A seta só pisca quando existe seta na tela; sem seta o app não esconde nada (varredura a cada 250 ms). Com seta, 1 captura a cada 700 ms.
- Stockfish roda com prioridade baixa (`nice`) e menos threads/hash por padrão; se o celular esquenta (Android 10+), o app reduz as threads sozinho.
- Build "release" (não depurável) em vez de debug.

**Lances melhores**
- Stockfish compilado com `armv8-dotprod` (instruções SDOT): bem mais nós por segundo.
- Análise contínua: a 1ª seta aparece em poucos ms e vai sendo refinada; para sozinha quando o melhor lance se estabiliza (ou ao achar mate), poupando bateria.
- Nunca fica seta velha na tela: ao mudar a posição ela some na hora.
- % de vitória vem do WDL real do Stockfish.
- Vez de jogar deduzida pelo que mudou no tabuleiro (aguenta você + adversário jogando entre duas leituras) e conferida por xeque (o lado que não joga nunca pode estar em xeque).
- Posições impossíveis (leitura errada) são descartadas antes de chegar ao motor. En passant só quando é válido.
- Temas de tabuleiro: chess.com verde, marrom e azul, e lichess marrom.
- A calibração fica salva: depois de calibrar uma vez, funciona também no meio de uma partida.

## Modos (botão no app; vale ao tocar em Iniciar)
<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:5ffee7484e2b82c4e9a912ed8b50019d01f3cd93eac498e7251b3418e718dd4c -->

| Modo | Threads (8 núcleos) | Hash | Tempo de busca | Captura |
|---|---|---|---|---|
| Leve | 2 | 32 MB | até 5 s, com parada antecipada | 540 px |
| Equilibrado | 4 | 64 MB | até 10 s, com parada antecipada | 720 px |
| Máximo (padrão) | 5 | 128 MB | até 20 s, com parada antecipada | 1080 px |
| Profundo | 5 | 128 MB | até 60 s | 1080 px |

<!-- /coderabbit-ai-generated:v1 -->

Também dá para escolher 1, 2 ou 3 setas. Com 1 seta o motor foca todo o esforço no melhor lance.

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:25162aec4a098ebd122bb3beed7e532aa626b2ec1669ae1b9847454a38660843 -->

## Navegador do app

Toque em **Treinar contra bots** para abrir o Chess.com no app e iniciar uma partida de treino.
Não é preciso conceder acesso à captura de tela nem calibrar o tabuleiro. Abra o menu no canto
superior para ver o estado da leitura, controlar as setas ou recarregar a página.

Quando o tabuleiro fornece o FEN completo, o app mantém os direitos de roque, a casa de en passant
e a vez de jogar. Se só as peças estiverem disponíveis, o app usa a indicação da página ou uma
mudança observada para identificar a vez. Nesse modo, os direitos de roque e en passant podem ficar
indisponíveis. Para páginas que só desenham o tabuleiro e não expõem a posição, use a sobreposição
com calibração descrita abaixo.

Para testar o leitor sem instalar o app, rode `python3 -m http.server 4173 --directory app/src`
na raiz do repositório e abra `http://localhost:4173/test/web/` no Chromium.

## Como usar a sobreposição

<!-- /coderabbit-ai-generated:v1 -->

1. Abra o app, escolha o modo, toque em Iniciar e dê as permissões (sobrepor apps, captura de tela, notificações).
2. Abra o chess.com numa partida NOVA (posição inicial) para calibrar (aparece "Calibrado!"). Só precisa fazer isso uma vez.
3. As setas aparecem quando for a sua vez. Avaliação: + = vantagem para você, #N = mate em N. Para parar, toque na notificação.

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:893ce288c4839588dc5aa8d97a974ad272496288f3068252e9c446965d64d701 -->

## Reduzir travamentos

A opção **Suavidade** fica ligada por padrão e limita o motor a até 2 threads e 64 MB de hash,
reservando um núcleo quando possível. Os limites da tabela acima valem com a suavidade desligada.
Com menos recursos, o motor pode alcançar menor profundidade no mesmo tempo.

Altere a opção na tela inicial antes de abrir o navegador ou iniciar a sobreposição.
O modo **Profundo** ainda pode pensar por até 60 segundos; com **Auto** ligado, ele espera
o resultado final. Para respostas mais rápidas, escolha **Leve** ou **Equilibrado**.

## Limitações


<!-- /coderabbit-ai-generated:v1 -->

- O motor exige CPU com `dotprod` (Cortex-A75/A55 ou mais novo). Se aparecer erro de CPU, troque `ARCH=armv8-dotprod` por `ARCH=armv8` no `build.yml` e a chave do cache.
- A seta ainda some por ~0,1 s a cada ~0,7 s enquanto está na tela (para não entrar no print).
- Se trocar de tema de peças/tabuleiro, use "Recalibrar".
- Stockfish é GPLv3: se distribuir o app, siga a licença.
