package com.pmart.hybridquery.domain;

import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 고객 앱 안내 문서 → 고객 앱 화면 이름(BR-118, 계약 0.19.0 — 2026-12-02 사용자 "(나)로 표 먼저", "이대로 만들고"). 백엔드는 앱 경로를
 * 모른다 — 화면 이름만 주고 경로는 앱이 정한다. 같은 내용 화면이 없는 문서(06 주문·결제·이용 요금)는 null.
 *
 * <p>문서 ID = 저장소 경로 {@code customer/customer_app/NN-<이름>.md}. 문서 이름이 바뀌면 이 표도 같이 고친다.
 */
public final class AppScreens {

  private static final Pattern APP_GUIDE =
      Pattern.compile("^(?:.*/)?customer_app/(?:\\d+-)?([a-z0-9-]+)\\.md$");

  /** 문서 이름(번호 뒤) → 화면 이름. 표 = 2026-12-02 PC 1 백엔드 제안, 사용자 승인. */
  static final Map<String, String> SCREENS =
      Map.ofEntries(
          Map.entry("signup-login", "MY_INFO"),
          Map.entry("withdrawal", "WITHDRAWAL"),
          Map.entry("wishlist", "WISHLIST"),
          Map.entry("consents-privacy", "TERMS"),
          Map.entry("customer-center", "SUPPORT"),
          Map.entry("delivery-area-address", "ADDRESSES"),
          Map.entry("order-cancel", "ORDERS"),
          Map.entry("delivery-status", "ORDERS"),
          Map.entry("not-received-misdelivery", "ORDERS"),
          Map.entry("shortage", "ORDERS"),
          Map.entry("missing-damaged-item", "ORDERS"),
          Map.entry("return-exchange", "ORDERS"),
          Map.entry("refund", "CLAIMS"),
          Map.entry("notifications", "NOTIFICATION_SETTINGS"),
          Map.entry("reviews", "REVIEWS"));

  private AppScreens() {}

  /** 고객 앱 안내 문서면 그 화면 이름, 아니면(또는 짝이 없으면) null. */
  public static @Nullable String of(@Nullable String documentId) {
    if (documentId == null) {
      return null;
    }
    var m = APP_GUIDE.matcher(documentId);
    return m.matches() ? SCREENS.get(m.group(1)) : null;
  }
}
