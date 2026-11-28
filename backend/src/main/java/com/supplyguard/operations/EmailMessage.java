package com.supplyguard.operations;

import java.util.List;

record EmailMessage(String from, List<String> to, String subject, String html, String text) {}