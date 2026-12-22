package com.meaivision.trading.base.transport.http;

import java.util.List;
import java.util.Map;

public record ApiResponse(int status, String body, Map<String, List<String>> headers) {}
