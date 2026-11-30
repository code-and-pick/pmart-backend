package com.pmart.common.web;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * {@link ElasticsearchAccess}({@code pmart.elasticsearch.*}) 를 빈으로 — ES 에 붙는 서비스가 클라이언트를 만들 때 적용한다.
 */
@AutoConfiguration
@EnableConfigurationProperties(ElasticsearchAccess.class)
public class ElasticsearchAccessAutoConfiguration {}
