/*
 * Copyright (C) 2026 Vinicius
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.vinicius.leitor.toque;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.util.SparseArray;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Acha o elemento que está num ponto da tela, olhando as janelas de cima para baixo, como o
 * Android faz com o dedo. Usado pelo toque direto e para recolocar o foco perdido no elemento que
 * ficou no mesmo lugar.
 */
public final class BuscaPorPonto {

  /** Profundidade máxima da árvore percorrida na busca. */
  private static final int PROFUNDIDADE_MAXIMA = 80;

  private BuscaPorPonto() {}

  /**
   * Acha o nó mais fundo sob o ponto, na janela de cima que contém o ponto. Devolve nulo se o
   * ponto cai no teclado, numa janela sem conteúdo acessível ou fora de qualquer elemento.
   */
  public static @Nullable AccessibilityNodeInfo noSobOPonto(
      AccessibilityService servico, int display, float x, float y, Rect limitesSaida) {
    List<AccessibilityWindowInfo> janelas = null;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      SparseArray<List<AccessibilityWindowInfo>> todas = servico.getWindowsOnAllDisplays();
      janelas = todas.get(display);
    }
    if (janelas == null) {
      janelas = servico.getWindows();
    }
    if (janelas == null || janelas.isEmpty()) {
      return null;
    }
    List<AccessibilityWindowInfo> ordenadas = new ArrayList<>(janelas);
    // A janela de camada mais alta fica por cima e recebe o toque.
    ordenadas.sort((a, b) -> Integer.compare(b.getLayer(), a.getLayer()));
    int px = Math.round(x);
    int py = Math.round(y);
    Rect r = new Rect();
    for (AccessibilityWindowInfo janela : ordenadas) {
      janela.getBoundsInScreen(r);
      if (!r.contains(px, py)) {
        continue;
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Region regiao = new Region();
        janela.getRegionInScreen(regiao);
        if (!regiao.isEmpty() && !regiao.contains(px, py)) {
          continue;
        }
      }
      int tipo = janela.getType();
      if (tipo == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
        // Teclado: a digitação ao levantar o dedo continua do jeito do TalkBack.
        return null;
      }
      if (tipo == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
          || tipo == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY) {
        continue;
      }
      AccessibilityNodeInfo raiz =
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
              ? janela.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID)
              : janela.getRoot();
      if (raiz == null) {
        continue;
      }
      return noMaisFundo(raiz, px, py, limitesSaida);
    }
    return null;
  }

  /**
   * Acha o nó mais fundo num ponto, dentro de uma janela específica. Devolve nulo se a janela não
   * existe mais, se é o teclado ou se o ponto não cai em nenhum elemento dela.
   */
  public static @Nullable AccessibilityNodeInfo noNaJanela(
      AccessibilityService servico, int idJanela, int x, int y) {
    List<AccessibilityWindowInfo> janelas = new ArrayList<>();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      SparseArray<List<AccessibilityWindowInfo>> todas = servico.getWindowsOnAllDisplays();
      for (int i = 0; i < todas.size(); i++) {
        janelas.addAll(todas.valueAt(i));
      }
    } else {
      List<AccessibilityWindowInfo> padrao = servico.getWindows();
      if (padrao != null) {
        janelas.addAll(padrao);
      }
    }
    for (AccessibilityWindowInfo janela : janelas) {
      if (janela.getId() != idJanela) {
        continue;
      }
      if (janela.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
        return null;
      }
      AccessibilityNodeInfo raiz = janela.getRoot();
      if (raiz == null) {
        return null;
      }
      return noMaisFundo(raiz, x, y, new Rect());
    }
    return null;
  }

  private static @Nullable AccessibilityNodeInfo noMaisFundo(
      AccessibilityNodeInfo raiz, int x, int y, Rect limitesSaida) {
    Rect r = new Rect();
    raiz.getBoundsInScreen(r);
    if (!r.contains(x, y)) {
      return null;
    }
    AccessibilityNodeInfo atual = raiz;
    limitesSaida.set(r);
    for (int profundidade = 0; profundidade < PROFUNDIDADE_MAXIMA; profundidade++) {
      AccessibilityNodeInfo escolhido = null;
      int ordemEscolhido = Integer.MIN_VALUE;
      Rect limitesEscolhido = new Rect();
      int filhos = atual.getChildCount();
      for (int i = filhos - 1; i >= 0; i--) {
        AccessibilityNodeInfo filho = atual.getChild(i);
        if (filho == null || !filho.isVisibleToUser()) {
          continue;
        }
        filho.getBoundsInScreen(r);
        if (!r.contains(x, y)) {
          continue;
        }
        // Entre filhos sobrepostos, fica o desenhado por último (por cima).
        int ordem = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ? filho.getDrawingOrder() : 0;
        if (escolhido == null || ordem > ordemEscolhido) {
          escolhido = filho;
          ordemEscolhido = ordem;
          limitesEscolhido.set(r);
        }
      }
      if (escolhido == null) {
        break;
      }
      atual = escolhido;
      limitesSaida.set(limitesEscolhido);
    }
    return atual;
  }
}
