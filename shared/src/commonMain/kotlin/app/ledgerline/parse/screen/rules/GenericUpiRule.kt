package app.ledgerline.parse.screen.rules

// Fallback for any allowlisted app without its own rule, and the safety net when an app's own
// rule stops matching after a redesign. Lower confidence: the matcher may send these to review.
// requireAll insists on a UPI/UTR/reference label so a generic "successful" banner (e.g. a
// profile update) is not read as a payment.
internal const val GENERIC_UPI_RULE = """
{
  "id": "generic.upi_result", "app": "upi", "version": 1, "confidence": 0.55,
  "packages": ["*"],
  "successMarkers": ["Payment Successful", "Paid Successfully", "Transaction Successful", "Money Sent Successfully", "Sent Successfully", "Payment Complete(?:d)?", "Received Successfully"],
  "failureMarkers": ["Payment Failed", "Transaction Failed", "Payment Unsuccessful", "\\bdeclined\\b"],
  "pendingMarkers": ["Payment Pending", "Transaction Pending", "Payment Processing"],
  "creditMarkers": ["^Received from", "Received Successfully", "Money Received"],
  "excludeMarkers": ["Enter Amount", "is requesting", "Collect Request", "Request Money", "Enter (?:UPI )?PIN", "Cashback (?:offer|up to)", "Mini Statement", "Account Statement"],
  "requireAll": ["UPI|UTR|Ref(?:erence)?\\.? (?:No|ID|Number)|Transaction ID"],
  "fields": {
    "amount": [{"regex": "((?:₹|Rs\\.?|INR)\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee": [{"afterLabel": "^(?:Paid to|Sent to|To|Received from|From)$"}, {"regex": "^(?:Paid to|Sent to|Received from)[:\\s]+(.+)$"}],
    "vpa": [{"regex": "([A-Za-z0-9][A-Za-z0-9.\\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})"}],
    "utr": [{"regex": "(?:UTR|UPI Ref(?:erence)?\\.?(?: No\\.?| ID)?|UPI Transaction ID|Ref(?:erence)?\\.? No\\.?)[^0-9\\n]{0,6}\\n?([0-9]{12})(?![0-9])"}],
    "account": [{"regex": "^(?:Debited from|Paid from|From)[:\\s]+(.*[Xx*•]{2,}[0-9]{4})$"}],
    "time": [{}]
  },
  "fixtures": [
    {"name": "cred_style_success", "packageName": "com.dreamplug.androidapp",
     "expect": {"outcome": "MATCH", "status": "CONFIRMED", "amountPaise": 89900, "payee": "Mega Mart", "utr": "412345678907", "ruleId": "generic.upi_result", "occurredAt": "SEEN"},
     "root": {"ch": [{"t": "Payment Successful"}, {"t": "₹899"}, {"t": "Paid to"}, {"t": "Mega Mart"}, {"t": "UPI Ref No."}, {"t": "412345678907"}]}},
    {"name": "failure", "packageName": "com.mobikwik_new",
     "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 25000},
     "root": {"ch": [{"t": "Payment Failed"}, {"t": "₹250"}, {"t": "UPI transaction could not be completed"}]}},
    {"name": "pending", "packageName": "com.mobikwik_new",
     "expect": {"outcome": "MATCH", "status": "PENDING", "amountPaise": 12000, "vpa": "chai.wala@okaxis"},
     "root": {"ch": [{"t": "Payment Pending"}, {"t": "₹120"}, {"t": "Paid to"}, {"t": "chai.wala@okaxis"}, {"t": "UPI"}]}},
    {"name": "profile_success_not_payment", "packageName": "com.dreamplug.androidapp", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [{"t": "Profile updated"}, {"t": "Transaction Successful"}, {"t": "Your rewards: ₹50"}]}},
    {"name": "cashback_not_payment", "packageName": "com.dreamplug.androidapp", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [{"t": "Cashback up to ₹100 on UPI"}, {"t": "Payment Successful stories"}, {"t": "Pay now"}]}}
  ]
}
"""
