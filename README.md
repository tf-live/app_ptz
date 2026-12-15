# TF PTZ

App de Android para controlar câmeras PTZ com joystick suave, **ver a imagem da câmera selecionada** e **ligar e
desligar o Tracking de cada câmera**. Feito para as câmeras Runpu 4K NDI da TF Eventos, mas fala o protocolo VISCA
sobre IP, que a maioria das câmeras PTZ usa.

## O que o app faz

A tela segue o estilo de uma mesa de controle: teclas "físicas", faders e um joystick grande.

- **Teclas das câmeras** (até 8): a selecionada fica **vermelha**. A luz no canto fica verde quando a câmera responde e
  vermelha quando não responde. A etiqueta **TRK** aparece quando o tracking dela está ligado. Só aparecem as câmeras
  cadastradas e **uma** tecla **+** logo depois delas (toque para cadastrar mais uma; ela passa para a posição seguinte
  e some quando chega em 8). Com até 3 câmeras fica só uma fileira e o vídeo ganha espaço. **Segure** a tecla de uma
  câmera para abrir o cadastro dela.
- **Joystick suave**: partida e parada macias (padrão "Macio"; ajuste em AJUSTES > Joystick > Suavidade), curva de
  sensibilidade (devagar perto do centro, rápido só no fim do curso), zona morta e ímã de eixo (panorâmica reta). **O anel acende em azul na direção para onde você empurra**, mais
  forte quanto mais longe do centro. Anda em todas as direções, inclusive na diagonal; as teclas redondas **↔** e
  **↕** (opcionais) travam um eixo. O joystick fica sempre na ponta direita, sem nenhuma tecla do lado direito dele,
  que é onde fica a mão (em pé ou deitado). As travas ficam do lado esquerdo.
- **Fader VEL**: velocidade máxima do joystick (10 a 100 %).
- **Fader de zoom com mola** (T em cima, W embaixo): quanto mais longe do meio, mais rápido; soltou, para. Também acende
  para o lado do zoom.
- **Preview da câmera selecionada** (vídeo RTSP) na mesma tela. Trocou de câmera, trocou a imagem. Se a câmera parar de
  responder ao controle, aparece uma faixa vermelha embaixo do vídeo.
- **TRACKING**: liga e desliga o tracking da câmera selecionada (verde = ligado; "?" = a câmera ainda não informou).
- **TRK ALL OFF**: desliga o tracking de todas as câmeras de uma vez, seja qual for a selecionada. Fica vermelha quando
  alguma câmera está com tracking ligado e avisa se alguma não respondeu.
- **12 predefinições** por câmera, com foto da imagem na hora de gravar (teclas **SALVAR** e **APAGAR**). **SALVAR fica
  ligada até você tocar nela de novo**, então dá para gravar várias seguidas, mesmo trocando de câmera. Ficam no app
  (padrão, não mexem na memória da câmera) ou, se preferir, na memória da própria câmera.
- **HOME**, **AJUSTES** e foco (AF, MF, AF 1x, PERTO e LONGE; PERTO e LONGE valem enquanto o dedo estiver na tecla).
- Funciona com o celular em pé ou deitado.

## Como instalar (GitHub Actions)

O app é compilado no GitHub, igual ao TF vMix Cut.

1. Crie um repositório novo e envie todos os arquivos desta pasta.
   - O envio pelo site do GitHub **não leva pastas que começam com ponto**. Depois do envio, vá em *Add file > Create
     new file*, digite o nome `.github/workflows/main.yml` e cole o conteúdo do arquivo de mesmo nome desta pasta.
2. Aba **Actions**: o build roda sozinho a cada envio (ou toque em *Run workflow*). Leva uns 5 a 10 minutos.
3. Quando terminar, abra **Releases** (lado direito da página do repositório) e baixe **TF-PTZ.apk** no celular.
4. Instale (o Android pede para permitir "instalar apps desconhecidos" na primeira vez). A chave de assinatura é sempre
   a mesma, então as versões novas instalam por cima das antigas sem perder as câmeras e predefinições.
5. Se o build falhar, o próprio workflow abre um aviso na aba **Issues** com os erros do compilador.

## Primeiro uso

1. Abra o app e toque numa tecla **+** (ou no vídeo) para adicionar a primeira câmera.
2. Digite o **IP da câmera** e toque em **Detectar tudo**. O app descobre sozinho como controlar (TCP 5678, UDP 1259
   ou Sony 52381) e qual endereço de vídeo RTSP a câmera tem. O celular precisa estar **na mesma rede** da câmera.
3. Em **Tracking**, toque em **Detectar tracking** (veja a seção abaixo).
4. **Salvar câmera**. Repita nas outras teclas **+**. Para mudar depois: segure a tecla da câmera (ou AJUSTES > câmera).

## Tracking (ligar e desligar o rastreamento da câmera)

Cada família de câmeras liga o tracking com um comando VISCA diferente, e **o comando da Runpu não é público** (não
achei no site nem nos manuais). Por isso o app tem quatro jeitos:

| Tipo | Liga | Desliga | Lê o estado | Onde aparece |
| --- | --- | --- | --- | --- |
| **C** (padrão) | `81 0A 01 32 00 00 02 01 FF` | `81 0A 01 32 00 00 02 00 FF` | `81 09 01 32 FF` | manual oficial de câmeras PTZ com IA da Zowietek (modos "Real-time Tracking", "Area Tracking"...) |
| **A** | `81 0A 11 54 02 FF` | `81 0A 11 54 03 FF` | `81 09 7E 11 54 FF` | câmeras 4K com IA da SMTAV (BX30UHD-N) e M4Sol |
| **B** | `81 0A 11 A3 01 FF` | `81 0A 11 A3 00 FF` | `81 09 7E 11 54 FF` | outras câmeras com IA da SMTAV ("human figure tracking") |
| **Outro** | você digita | você digita | — | o que estiver no manual da câmera |

O padrão é o **Tipo C** porque o manual da Runpu 4K NDI (RP-HD66K-20N) fala em "Real-time Tracking" e "Zone Tracking",
os mesmos nomes usados pela família do Tipo C. Ainda assim **não está confirmado** para as suas câmeras: use a detecção.

Como acertar:

1. No cadastro da câmera (segure a tecla dela), em **Tracking**, toque em **Detectar tracking**. Primeiro o app só **pergunta** o estado do tracking de
   cada jeito (isso não muda nada na câmera) e testa antes o tipo que a câmera soube responder. Para testar, liga o
   tracking por um instante, confere pela leitura do estado e devolve ao que estava (ou deixa desligado, se a câmera
   não informa o estado). Se achar, já escolhe o tipo.
2. Para tirar a dúvida, use **Testar LIGAR** e **Testar DESLIGAR** olhando a câmera.
3. Se nenhum dos tipos funcionar, escolha **Outro** e digite os comandos que estão no manual de comandos VISCA da
   câmera (procure por "tracking" ou "auto tracking") ou peça ao suporte da Runpu. Aceita `81 0A 11 54 02 FF`,
   `81,0a,11,54,02,ff`, `0x81 0x0A ...` ou tudo junto. O comando precisa começar com `81` e terminar com `FF`.
   Outro exemplo que aparece em manuais (BirdDog): `81 0B 07 01 02 FF` liga e `81 0B 07 01 03 FF` desliga.

Bom saber:

- Com o tracking **ligado**, a câmera pode seguir a pessoa e ignorar o joystick. Para operar à mão, desligue o tracking
  (ou toque em **TRK ALL OFF** para desligar o de todas).
- No Tipo C, "ligar" usa o modo "Real-time Tracking" (o modo 1). Para outro modo (por exemplo o de área), use **Outro**
  com o último byte antes do `FF` trocado (`02` Stage, `03` Area, `04` Intelligent Framing).
- As mensagens do app dizem se a câmera **confirmou** o estado ou só **aceitou** o comando. Em câmeras que não informam
  o estado, o botão mostra o que foi mandado por último (e fica com "?" até o primeiro toque).
- A detecção e os testes mexem no tracking por um instante. Com a câmera no ar, faça isso sem ninguém na cena.
- O controle do tracking por HTTP (`/cgi-bin/ptzctrl.cgi`), que algumas câmeras têm, não está incluído. Se a Runpu só
  aceitar por HTTP, dá para acrescentar depois.

## Sobre o vídeo (preview)

- O app usa o **fluxo RTSP** da câmera. Prefira o **fluxo secundário** (menor): é leve e não trava no celular.
  A detecção escolhe sozinha; caminhos comuns são `/live/av1` (secundário) e `/live/av0` (principal).
- **NDI não está incluído**: no Android ele não é prático, então o app usa o fluxo RTSP. O NDI das câmeras continua
  funcionando normalmente no PC.
- O vídeo tem atraso de meio a um segundo. É só para você enxergar o que a câmera pega; o movimento da câmera não
  espera o vídeo.
- Plano B, se o vídeo do app não agradar: use o **modo de tela dividida do Android** com o app **PanTiltZoom** em cima
  e o **VLC** (Mídia > Abrir fluxo de rede > o endereço `rtsp://IP:554/...`) embaixo.

## Se algo não funcionar

- **Luz vermelha na tecla da câmera** (ou faixa vermelha no vídeo): o celular não está falando com ela. Confira o
  IP, a rede (mesma da câmera) e se o VISCA sobre IP está ligado na câmera. Toque em **Detectar controle**.
- **Sem imagem**: toque no vídeo para reconectar, ou em **Detectar vídeo**. Algumas câmeras pedem usuário e senha de
  vídeo (campos no cadastro).
- **Imagem travando**: desligue **Menor atraso** nos Ajustes ou use o fluxo secundário.
- **Qualquer outra coisa**: AJUSTES > **Copiar diagnóstico** e cole na conversa. Ele mostra o que o app conseguiu falar com
  cada câmera, inclusive o estado do tracking.

## Para quem mexe no código

```
app/src/main/java/br/com/tfeventos/ptz/
  core/    VISCA, conexão com a câmera, motor do joystick, tracking e detecção automática (Kotlin puro, testado)
  data/    câmeras, ajustes, predefinições e miniaturas guardados no aparelho
  net/     fixa o tráfego no Wi-Fi
  video/   player do preview (Media3 / ExoPlayer, RTSP)
  ui/      telas (Jetpack Compose)
tools/     câmera de mentira (Python) e testes do núcleo
```

O núcleo (`core/`) não depende de Android e tem testes que rodam contra uma câmera de mentira, sem câmera de verdade:

```
tools/run_core_tests.sh
```

Precisa de Java e Python 3. O script usa o compilador Kotlin que vem dentro do Gradle; se o Gradle estiver em outro
lugar, rode com `GRADLE_LIB=/caminho/do/gradle/lib tools/run_core_tests.sh`. Os testes cobrem os comandos VISCA, o
motor do joystick, TCP / UDP / Sony, detecção automática de controle e de vídeo (inclusive com senha) e o tracking.

A parte de Android (telas, vídeo, armazenamento) é compilada só no GitHub Actions.

TF PTZ 1.0 • TF Eventos
