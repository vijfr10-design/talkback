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

package com.vinicius.leitor.configuracoes;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Bundle;
import androidx.core.content.ContextCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment;

/** Tela Atalhos contextuais: liga/desliga por contexto e palavras-chave. */
public class AtalhosContextuaisFragment extends TalkbackBaseFragment {

  public AtalhosContextuaisFragment() {
    super(R.xml.bbsr_atalhos_contextuais_preferences);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    // Atender e encerrar pelo atalho precisa desta permissão; sem ela, o atalho
    // tenta apertar o botão de atender ou encerrar na tela de chamada.
    if (getContext() != null
        && ContextCompat.checkSelfPermission(getContext(), Manifest.permission.ANSWER_PHONE_CALLS)
            != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.ANSWER_PHONE_CALLS}, 1);
    }
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_bbsr_atalhos);
  }
}
