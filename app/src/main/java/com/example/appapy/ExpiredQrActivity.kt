package com.example.appapy

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

class ExpiredQrActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_expired_qr)

        val extras = intent.extras

        findViewById<MaterialButton>(R.id.buttonWaitPayment).setOnClickListener {
            startActivity(Intent(this, QrActiveActivity::class.java).apply { if (extras != null) putExtras(extras) })
            finish()
        }

        findViewById<MaterialButton>(R.id.buttonNewQr).setOnClickListener {
            startActivity(Intent(this, GeneratingQrActivity::class.java).apply { if (extras != null) putExtras(extras) })
            finish()
        }
    }
}