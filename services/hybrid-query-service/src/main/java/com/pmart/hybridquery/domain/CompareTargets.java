package com.pmart.hybridquery.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 비교 질문에서 비교 대상 낱말 뽑기(지시서 1011 §8.2) — "신라면이랑 진라면 차이가 뭐예요?" → [신라면, 진라면]. 규칙만(모델 없음). 대상을 지어내지 않는다:
 * 두 개를 못 찾으면 호출자가 대상을 다시 묻는다.
 */
public final class CompareTargets {

  /** 비교 낱말과 그 뒤 꼬리(질문 끝맺음)를 떼어 낸다. */
  static final Pattern TAIL =
      Pattern.compile(
          "\\s*(의\\s*)?(차이|비교|뭐가\\s*나아|뭐가\\s*더|어떤\\s*게\\s*나|어느\\s*게\\s*나|어떤게\\s*나|어느게\\s*나).*$");

  static final Pattern JOIN = Pattern.compile("(이랑|랑|하고|와|과)$");

  private CompareTargets() {}

  /** 대상 낱말 목록(2개 이상이면 비교 가능). 순서는 질문 순서. */
  public static List<String> of(String question) {
    String q = question == null ? "" : question.strip();
    q = TAIL.matcher(q).replaceFirst("");
    q = q.replaceAll("\\s+(vs|VS|대)\\s+", ",").replace("、", ",");
    List<String> out = new ArrayList<>();
    StringBuilder cur = new StringBuilder();
    for (String part : q.split(",")) {
      for (String token : part.strip().split("\\s+")) {
        if (token.isEmpty()) {
          continue;
        }
        var m = JOIN.matcher(token);
        boolean join =
            m.find()
                && token.length() > m.group().length()
                // "와·과"는 이름 끝일 수 있다("사과") — 남는 글자가 2자 이상일 때만 이음말로
                && (!(m.group().equals("와") || m.group().equals("과"))
                    || token.length() - m.group().length() >= 2);
        if (join) {
          // 이음말이 붙은 낱말 = 한 대상의 끝
          cur.append(cur.isEmpty() ? "" : " ").append(token, 0, m.start());
          out.add(cur.toString());
          cur.setLength(0);
        } else {
          cur.append(cur.isEmpty() ? "" : " ").append(token);
        }
      }
      if (!cur.isEmpty()) {
        out.add(cur.toString());
        cur.setLength(0);
      }
    }
    out.removeIf(String::isBlank);
    return out;
  }
}
