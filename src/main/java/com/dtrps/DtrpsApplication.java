package com.dtrps;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class DtrpsApplication {
  public static void main(String[] args) {
    // PostgreSQL 16 (Debian 13) không nhận alias cũ "Asia/Saigon" của Windows JVM
    if ("Asia/Saigon".equals(TimeZone.getDefault().getID())) {
      TimeZone.setDefault(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
    }
    SpringApplication.run(DtrpsApplication.class, args);
  }
}
