# CLAUDE.md — Bro Blind Screen Reader

## Contexto
- Fork do TalkBack do Google (Apache 2.0). Objetivo de longo prazo: leitor de tela
  próprio para Android chamado **Bro Blind Screen Reader** (antes "Leitor Vini";
  o nome antigo ainda aparece em nomes internos, como pacotes Java, keystore e
  nome do arquivo APK, que foram mantidos de propósito).
- O dono do projeto é cego, usa leitor de tela e não tem experiência com programação.
  Responda a ele em português, em texto corrido simples, sem tabelas, sem listas e
  sem formatação markdown (atrapalham o leitor de tela). Explique o que ele precisa
  fazer no celular ou no GitHub de forma concreta.
- Não há Android SDK no ambiente de sessão do Claude; a compilação é validada pelo
  GitHub Actions (workflow `.github/workflows/compilar-apk.yml`). Acompanhe os runs
  com as ferramentas do GitHub e corrija até ficar verde.

## Prioridades do projeto
1. Gestos com resposta muito mais rápida que o TalkBack.
2. Personalização extrema, no estilo do leitor de tela chinês Jieshuo (Commentary
   Screen Reader).

## Decisões tomadas (etapa 1: só renomear e compilar, sem mudar comportamento)
- `applicationId` = `com.vinicius.leitor`, definido em `shared.gradle`
  (`talkbackApplicationId`). Todo o resto deriva dele: `BuildConfig.APPLICATION_ID`,
  `BuildConfig.TALKBACK_APPLICATION_ID` (módulo utils), recurso `@string/app_id`,
  e as authorities dos providers (`${applicationId}.providers.*`) no manifest.
- O `namespace` do módulo raiz continua `com.android.talkback`, e os pacotes Java
  (`com.android.talkback.*`, `com.google.android.accessibility.*`,
  `com.google.android.marvin.talkback.TalkBackService`) NÃO foram renomeados.
  Isso é intencional: nomes de classe não conflitam entre apps, e renomear
  quebraria referências (ex.: `settingsActivity` nos XML de accessibilityservice).
- Nome visível: `@string/talkback_title` = "Bro Blind Screen Reader" (rótulo do
  serviço de acessibilidade e do app). `talkback_preferences_title` e os textos de
  `leitor_vini.xml` citam "Bro Blind Screen Reader" em todos os idiomas. Outros textos da interface (tutoriais etc.)
  ainda mencionam "TalkBack"; trocar depois, se desejado.
- Assinatura: keystore fixa em `keystore/leitor-vini.jks` (alias `leitorvini`,
  senhas `leitorvini`), guardada no repositório por ser projeto pessoal. Usada em
  debug e release. NUNCA trocar a chave, senão o celular exige desinstalar.
- `versionCode` = segundos desde 2024-01-01 UTC do instante da compilação
  (`LEITOR_BUILD_EPOCH`, definido pelo workflow; localmente usa a hora atual). Sempre
  crescente. `versionName` = tag do Release sem o "v" (`LEITOR_VERSION_NAME`), para o
  Obtainium comparar versões; localmente cai no valor antigo de `version.gradle`.
- Build no CI: Java 17 (Temurin), Gradle 8.14.3 (AGP 8.11.1 exige Gradle 8.13+),
  NDK 21.4.7075529 instalado via sdkmanager, tarefa `assemblePhoneRelease`.
- Publicação: cada run cria um GitHub Release novo com tag única
  `vAAAA.MM.DD-HHMMSS` (horário de Brasília), marcado como latest, com
  `LeitorVini_<AAAA-MM-DD_HHhMM>.apk` e uma cópia `LeitorVini.apk`. As notas do
  Release contêm a linha `versionCode=N`, lida pelo app. Compatível com Obtainium.
  (Os primeiros Releases usaram tags `build-<número>`.) Link fixo:
  https://github.com/vijfr10-design/talkback/releases/latest/download/LeitorVini.apk
- Licença: LICENSE original mantido; `NOTICE` informa que é baseado no TalkBack.
  Não usar "TalkBack" nem marcas do Google no nome do app.

## Renomeação para Bro Blind Screen Reader
- Só o nome visível mudou. O `applicationId` continua `com.vinicius.leitor` e os
  arquivos do Release continuam `LeitorVini*.apk`: mudar o identificador faria o
  Android tratar como outro app (sem atualizar por cima), e mudar o nome do arquivo
  quebraria o link fixo e o filtro `^LeitorVini\.apk$` configurado no Obtainium.

## Etapa 2: verificação de atualização no app
- Código em `talkback/src/main/java/com/vinicius/leitor/atualizacao/`
  (`VerificadorAtualizacao`, `ReceptorAtualizacao`). Textos e chaves em
  `talkback/src/main/res/values/leitor_vini.xml`.
- `TalkBackService.onServiceConnected` cria e inicia o verificador; `onUnbind` para.
  Verifica ao iniciar e, por um relógio de 1 hora, sempre que passaram 24 h da última
  verificação. Consulta `https://api.github.com/repos/vijfr10-design/talkback/releases/latest`.
- Se o `versionCode=N` das notas for maior que o instalado: fala curta + notificação.
  Tocar na notificação baixa o APK para `cacheDir/atualizacao/` e abre o instalador
  via FileProvider (`cache-path` em `res/xml/file_paths.xml`). Permissão
  `REQUEST_INSTALL_PACKAGES` no manifest.
- Configurações (tela principal, categoria "Atualizações"): chave para ligar/desligar
  (padrão ligado) e botão "Verificar atualização agora" (mostra diálogo com o resultado),
  tratado em `TalkBackPreferenceFragment`.

## Compilação local (sessões do Claude)
- O ambiente não vem com Android SDK, mas dá para instalar: command-line tools em
  `/opt/android-sdk` (`platforms;android-36`, `build-tools;36.0.0`), JDK 17 Temurin
  em `/opt/jdk-17*`, `local.properties` com `sdk.dir=/opt/android-sdk` (ignorado pelo
  git) e um init script local em `~/.gradle/init.d/` trocando o Maven Central pelo
  espelho `https://maven-central.storage-download.googleapis.com/maven2/` (o Central
  devolve 429). Com isso, `gradle :compilePhoneReleaseJavaWithJavac` checa o Java em
  ~1 min, sem NDK. O APK final continua sendo feito pelo GitHub Actions.

## Melhorias de velocidade e personalização
### Etapa 1: medidor de latência
- `utils/src/main/java/com/vinicius/leitor/latencia/MedidorLatencia.java`: medição
  estática, barata quando desligada. Pontos de marcação: `TalkBackService.onGesture`
  (início; usa o horário do último MotionEvent do gesto quando o Android entrega),
  `FocusProcessorForLogicalNavigation.navigateToDefaultOrMacroGranularityTarget`
  (árvore de travessia e cálculo do próximo), `FocusManagerInternal.
  performAccessibilityFocusActionInternal` (aplicação do foco), evento
  TYPE_VIEW_ACCESSIBILITY_FOCUSED, `SpeechControllerImpl.speak` (texto montado),
  `FailoverTextToSpeech.speak` (envio ao TTS) e `onStart` do TTS (início do áudio).
- Fala "Foco X, fala Y milissegundos" (fila, sem histórico) e registra as fases no
  log com a tag `BBSR-Latencia`. Preferência `pref_bbsr_medidor_latencia` (padrão
  desligado), controlada por `ControleMedidor` (módulo talkback).

### Etapa 2: velocidade de gesto e foco
- `utils/.../com/vinicius/leitor/velocidade/ConfigVelocidade.java`: todos os atrasos do
  caminho gesto → foco → som → fala, com valor original, novo padrão (reduzido só quando
  seguro) e mínimo seguro, e comentário do motivo. Grupos: toque, eventos (cliques),
  conteúdo e rolagem, dicas, som de gesto, janelas. Níveis por grupo: original, padrão,
  rápido, mínimo. Modo turbo = mínimo em tudo + cache + som imediato.
- Mantidos no original de propósito (são janelas de filtro contra fala duplicada, não
  esperas): DELAY_AUTO_AFTER_STATE, DELAY_SELECTED_AFTER_FOCUS, TIMEOUT_TOLERANCE_MS
  (e web/TV), filtros de TextEventFilter.
- `CacheTravessia` (utils): guarda a OrderedTraversalStrategy (árvore + cache de nós que
  falam) por raiz de janela; invalidado no início de `TalkBackService.onAccessibilityEvent`
  por qualquer evento que possa mudar a estrutura; pré-calcula em uma HandlerThread depois
  de foco ou mudança de tela; prefetch de descendentes no Android 13+. Entra por
  `TraversalStrategyUtils.getTraversalStrategy`. Desligado por padrão (experimental).
- `AntecipacaoFoco` (talkback): ao aplicar o foco por navegação ou toque, interrompe a
  fala anterior e toca som + vibração na hora; o compositor
  (`EventTypeViewAccessibilityFocusedFeedbackRule`) não repete o som. Ligado por padrão.
- Fala enxuta: `GlobalVariables.getSpeakRoles/getUsageHintEnabled` e
  `TreeNodesDescription` (selecionado/não selecionado/somente leitura) consultam
  `ConfigVelocidade`.
- Velocidade de fala extra: multiplicador em `FailoverTextToSpeech` sobre a velocidade do
  sistema (até 4x).
- Telas: `VelocidadeFragment` (res/xml/bbsr_velocidade_preferences.xml) e
  `FalaEnxutaFragment` (bbsr_fala_enxuta_preferences.xml), na categoria "Personalização do
  Bro Blind" da tela principal. Chaves `bbsr_*` definidas em `ConfigVelocidade`.
  `ControleVelocidade` carrega e observa as preferências no serviço.

### Etapa 3: sons
- `utils/.../com/vinicius/leitor/sons/PacoteSons.java`: importa da pasta escolhida no
  seletor do Android (ACTION_OPEN_DOCUMENT_TREE) os arquivos cujo nome é o de um som do
  leitor (`PacoteSons.NOMES`, = nomes dos recursos R.raw) em ogg/mp3/wav/mid/midi, copiando
  para `filesDir/pacote_sons/`. `FeedbackController.playAuditory` consulta o pacote antes do
  som original (SoundPool para ogg/mp3/wav; MediaPlayer para MIDI). Sons que faltam usam o
  padrão. Nenhum som de terceiros no repositório.
- Tela `SonsFragment` (res/xml/bbsr_sons_preferences.xml): escolher pasta, remover pacote e
  lista de cada evento sonoro com descrição, nome do arquivo e toque para ouvir.

### Etapa 4: gestos e perfis
- Perfil global = gestos do TalkBack (`pref_shortcut_*`, tela
  TalkBackGestureShortcutPreferenceFragment). Perfis por app: preferências
  `bbsr_perfil|<pacote>|<id do gesto>` (valor da ação ou `BBSR_USAR_GLOBAL`) e a lista
  `bbsr_perfis_apps`; lógica em `talkback/.../com/vinicius/leitor/gestos/PerfisGestos.java`.
  `GestureShortcutMapping.getActionKeyFromGestureId` e `isSupportedGesture` consultam o
  perfil do app em primeiro plano (descoberto por `TalkBackService.
  pacoteDoAplicativoEmPrimeiroPlano`, só recalculado depois de eventos de janela).
- Todos os gestos de tela do Android podem receber ação (`GestureShortcutMapping.
  gestosPersonalizaveis`); os três que a tela do TalkBack não mostrava (toque duplo,
  toque duplo e segurar, dois dedos tocar e segurar) estão na tela Gestos e perfis.
- Ações novas (`AcoesBroBlind`, valores `BBSR_*`, executadas em
  `GestureController.performAction`): OCR da tela (captura + ML Kit), última notificação
  (guardada em `TalkBackService.onAccessibilityEvent`), hora e bateria, alternar Modo
  turbo, Fala enxuta e medidor. Repetir, copiar e pausar a fala reaproveitam as ações do
  TalkBack. Aparecem na categoria "Bro Blind Screen Reader" da lista de ações
  (`GestureListPreference.criarAcoesBroBlind`).
- Telas: `PerfisGestosFragment` (res/xml/bbsr_perfis_gestos_preferences.xml),
  `EscolherAppFragment`, `PerfilAppFragment` (base `BaseGestosFragment`). Exportar/importar
  JSON (`formato: bro-blind-perfis-gestos`) pelo seletor de arquivos do Android.

### Etapa 5: resposta ao toque (dedo na tela até o cursor)
- Medições do usuário: foco 25-50 ms e fala 150-250 ms depois do gesto, sem diferença
  sentida para o TalkBack. O que ele quer reduzir é o tempo do dedo encostar até o cursor
  responder. A maior parte é a espera do reconhecimento de gestos antes de começar a
  exploração por toque: ~300 ms no modo padrão (feito pelo Android, TouchExplorer, não dá
  para mudar) e 250 ms no modo em que o próprio leitor reconhece os gestos
  (`TouchInteractionMonitor.RequestTouchExplorationDelayed`, Android 13+, preferência
  existente `pref_talkback_gesture_detection_key`, que fica nas opções de desenvolvedor).
- Agora a tela Velocidade tem "Reconhecer gestos no próprio leitor" (mesma preferência;
  precisa desligar e ligar o serviço) e "Espera para a exploração por toque começar"
  (`bbsr_espera_exploracao`, 0 = padrão do TalkBack, até 50 ms), lida por
  `ConfigVelocidade.esperaExploracaoMs()` em `RequestTouchExplorationDelayed.post`
  (não vale para digitar com levantar o dedo). O Modo turbo usa 70 ms.
- O medidor de latência agora também começa a contar em TYPE_TOUCH_INTERACTION_START
  (dedo encostou), usando a hora do evento; um gesto reconhecido reinicia a contagem.

### Etapa 5b: correção dos gestos não reconhecidos (novembro de 2026)
- Problema relatado: com a espera em 70 ou 50 ms (ou Modo turbo, que usava 70 ms), o toque
  duplo e os deslizes não eram reconhecidos. Causa: quando a exploração por toque começa, o
  Android (TouchExplorer, estado TOUCH_EXPLORING) para de entregar ACTION_MOVE/ACTION_UP ao
  leitor e ignora o ACTION_DOWN seguinte, então o reconhecedor nunca vê o fim do primeiro
  toque. Além disso, a espera curta também encurtava a janela do segundo toque
  (`Math.min(remaining, espera)` em `RequestTouchExplorationDelayed.post`).
- Regra atual: a espera nunca fica abaixo de `ConfigVelocidade.ESPERA_EXPLORACAO_MINIMA_MS`
  (100 ms = `ViewConfiguration.getTapTimeout()`, o tempo máximo que `MultiTap` aceita para um
  toque; é também o menor valor que o próprio TalkBack oferece, opção 150 menos 50). Depois de
  o dedo levantar dentro do tempo de um toque, a janela volta à do TalkBack (250 ms desde o
  dedo encostar). Opções da tela: padrão, 200, 150 e 100. Valores antigos guardados são
  trocados por 150 (`ESPERA_EXPLORACAO_SEGURA_MS`) em `ControleVelocidade.corrigirEsperaAntiga`,
  e o Modo turbo usa 150 ms. Em 100 ms não há folga: um toque de 85 a 100 ms com o fim
  atrasado, um deslize que não anda 1 cm em 100 ms e o segundo dedo de um gesto de vários
  dedos que demora mais de 100 ms ainda se perdem (revisão independente do código).
- NÃO baixar esse mínimo. Para o cursor responder mais rápido que 100 ms sem perder gestos
  (como o Jieshuo), o caminho é outro: manter o Android em TOUCH_INTERACTING e o próprio
  leitor pôr o foco no elemento sob o dedo (achado pelas coordenadas do MotionEvent),
  desfazendo esse foco se o toque acabar virando toque duplo ou deslize. Ainda não foi feito.

### Etapa 6: atalhos contextuais estilo Jieshuo (issue 1)
- Ações novas `BBSR_ATALHO_DIREITO` e `BBSR_ATALHO_ESQUERDO` em `AcoesBroBlind`,
  executadas por `gestos/AtalhosContextuais.java`, atribuíveis a qualquer gesto no
  perfil global e nos perfis por aplicativo (o perfil continua decidindo qual gesto
  dispara; o atalho só decide o que fazer no contexto).
- Prioridade de contexto: chamada tocando/ativa (direito atende, esquerdo
  recusa/encerra; usa TelecomManager e, sem permissão, aperta o botão de atender ou
  encerrar na tela; permissão ANSWER_PHONE_CALLS no manifest), diálogo (botão
  principal/secundário por rótulo, em janela menor que a tela ou com classe Dialog),
  controle deslizante focado (+/- 5% via ACTION_SET_PROGRESS), campo de texto focado
  (cursor um caractere, falando o caractere; senha fala "caractere oculto"), lista
  (anda só entre itens principais largos com texto, pulando botões e controles
  secundários; no fim da parte visível rola e foca o item novo) e palavra-chave
  (clica controle cujo rótulo contém palavra configurada, listas separadas por lado).
- Tela `AtalhosContextuaisFragment` (res/xml/bbsr_atalhos_contextuais_preferences.xml)
  na categoria Personalização: liga/desliga por contexto, todos ligados por padrão
  exceto palavra-chave, e edição das palavras-chave (chaves `bbsr_atalho_*`).
- Sem contexto aplicável, fala "sem atalho aqui" e não move o foco.
