package com.civic.complaints.service;

public interface SmsGateway {
    void sendSms(String mobileNumber, String message);
}
