package com.soubhik.swiftdrop

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

// কালার প্যালেট (iOS + Chinese Flagship UI)
val DeepBg = Color(0xFF0B0E14)
val GlassCard = Color(0xFF161B26)
val GlassBorder = Color(0xFF283142)
val NeonBlue = Color(0xFF007AFF)
val NeonPurple = Color(0xFF8A2BE2)
val NeonCyan = Color(0xFF00E5FF)
val SuccessGreen = Color(0xFF34C759)

data class DiscoveredDevice(val endpointId: String, val name: String)
data class SelectedFile(val uri: Uri, val name: String, val size: String)
data class HistoryRecord(val name: String, val status: String, val isSent: Boolean)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = NeonBlue,
                    background = DeepBg,
                    surface = GlassCard,
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                SwiftDropApp()
            }
        }
    }
}

@Composable
fun SwiftDropApp() {
    val context = LocalContext.current
    val connectionsClient = remember { Nearby.getConnectionsClient(context) }
    val serviceId = "com.soubhik.swiftdrop"
    val deviceName = remember { "${Build.MODEL}_${(1000..9999).random()}" }
    val pairingPin = remember { (1000..9999).random().toString() }

    var selectedTab by remember { mutableStateOf(0) }
    var isScanning by remember { mutableStateOf(false) }
    var isAdvertising by remember { mutableStateOf(false) }
    var connectedEndpointId by remember { mutableStateOf<String?>(null) }
    var connectedDeviceName by remember { mutableStateOf<String?>(null) }
    var transferProgress by remember { mutableStateOf(0f) }
    var isTransferring by remember { mutableStateOf(false) }
    var incomingFileName by remember { mutableStateOf("Received_File") }

    val discoveredDevices = remember { mutableStateListOf<DiscoveredDevice>() }
    val selectedFiles = remember { mutableStateListOf<SelectedFile>() }
    val transferHistory = remember { mutableStateListOf<HistoryRecord>() }

    // পারমিশন রিকোয়েস্ট
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            perms.add(Manifest.permission.READ_MEDIA_IMAGES)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    // ফাইল পিকার
    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { uri ->
            val info = getFileDetails(context, uri)
            if (selectedFiles.none { it.uri == uri }) {
                selectedFiles.add(SelectedFile(uri, info.first, info.second))
            }
        }
    }

    // QR স্ক্যানার লঞ্চার
    val qrScannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.contents != null) {
            val scannedName = result.contents
            Toast.makeText(context, "Searching for $scannedName...", Toast.LENGTH_SHORT).show()
            isScanning = true
            connectionsClient.startDiscovery(
                serviceId,
                object : EndpointDiscoveryCallback() {
                    override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
                        if (info.endpointName == scannedName) {
                            connectionsClient.requestConnection(deviceName, id, createConnectionCallback(
                                context, connectionsClient,
                                onConnected = { epId, epName ->
                                    connectedEndpointId = epId
                                    connectedDeviceName = epName
                                    isScanning = false
                                },
                                onDisconnected = {
                                    connectedEndpointId = null
                                    connectedDeviceName = null
                                },
                                onProgress = { prog, active ->
                                    transferProgress = prog
                                    isTransferring = active
                                },
                                onFileNameReceived = { incomingFileName = it },
                                onFileSaved = { savedName ->
                                    transferHistory.add(0, HistoryRecord(savedName, "Completed", false))
                                }
                            ))
                        }
                    }
                    override fun onEndpointLost(id: String) {}
                },
                DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
            )
        }
    }

    // কানেকশন কলব্যাক ফাংশন
    val connectionLifecycleCallback = remember {
        createConnectionCallback(
            context, connectionsClient,
            onConnected = { epId, epName ->
                connectedEndpointId = epId
                connectedDeviceName = epName
                isScanning = false
                isAdvertising = false
            },
            onDisconnected = {
                connectedEndpointId = null
                connectedDeviceName = null
            },
            onProgress = { prog, active ->
                transferProgress = prog
                isTransferring = active
            },
            onFileNameReceived = { incomingFileName = it },
            onFileSaved = { savedName ->
                transferHistory.add(0, HistoryRecord(savedName, "Completed", false))
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DeepBg)
            .statusBarsPadding()
            .padding(16.dp)
    ) {
        // টপ হেডার
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "SwiftDrop",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    style = LocalTextStyle.current.copy(
                        brush = Brush.horizontalGradient(listOf(NeonCyan, NeonBlue, NeonPurple))
                    )
                )
                Text(
                    text = if (connectedDeviceName != null) "Connected: $connectedDeviceName" else "OFFLINE • WI-FI DIRECT",
                    color = if (connectedDeviceName != null) SuccessGreen else Color.Gray,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(GlassCard)
                    .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(text = "PIN: $pairingPin", color = NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // প্রোগ্রেস কার্ড (যখন ফাইল ট্রান্সফার চলবে)
        if (isTransferring) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(Brush.horizontalGradient(listOf(NeonBlue.copy(0.25f), NeonPurple.copy(0.25f))))
                    .border(1.dp, NeonCyan.copy(0.5f), RoundedCornerShape(24.dp))
                    .padding(16.dp)
            ) {
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Transferring...", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("${(transferProgress * 100).toInt()}%", color = NeonCyan, fontWeight = FontWeight.Bold)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { transferProgress },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                        color = NeonCyan,
                        trackColor = DeepBg
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // কন্টেন্ট এরিয়া
        Box(modifier = Modifier.weight(1f)) {
            when (selectedTab) {
                0 -> {
                    // হোম ও রাডার স্ক্রিন
                    Column(modifier = Modifier.fillMaxSize()) {
                        RadarView(
                            isScanning = isScanning,
                            devices = discoveredDevices,
                            onToggleScan = {
                                if (isScanning) {
                                    connectionsClient.stopDiscovery()
                                    isScanning = false
                                    discoveredDevices.clear()
                                } else {
                                    isScanning = true
                                    discoveredDevices.clear()
                                    connectionsClient.startDiscovery(
                                        serviceId,
                                        object : EndpointDiscoveryCallback() {
                                            override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
                                                if (discoveredDevices.none { it.endpointId == id }) {
                                                    discoveredDevices.add(DiscoveredDevice(id, info.endpointName))
                                                }
                                            }
                                            override fun onEndpointLost(id: String) {
                                                discoveredDevices.removeAll { it.endpointId == id }
                                            }
                                        },
                                        DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
                                    )
                                }
                            },
                            onDeviceClick = { device ->
                                connectionsClient.requestConnection(deviceName, device.endpointId, connectionLifecycleCallback)
                                Toast.makeText(context, "Connecting to ${device.name}...", Toast.LENGTH_SHORT).show()
                            }
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        // থ্রি-ডি গ্লাসমরফিক SEND ও RECEIVE বাটন
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(110.dp)
                                    .clip(RoundedCornerShape(26.dp))
                                    .background(Brush.linearGradient(listOf(NeonBlue, Color(0xFF0051D5))))
                                    .clickable {
                                        filePickerLauncher.launch(arrayOf("*/*"))
                                    }
                                    .padding(16.dp)
                            ) {
                                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                                    Icon(Icons.Default.ArrowUpward, null, tint = Color.White, modifier = Modifier.size(28.dp))
                                    Column {
                                        Text("SEND", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                        Text("Select files", color = Color.White.copy(0.8f), fontSize = 11.sp)
                                    }
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(110.dp)
                                    .clip(RoundedCornerShape(26.dp))
                                    .background(Brush.linearGradient(listOf(NeonPurple, Color(0xFF5A189A))))
                                    .clickable {
                                        selectedTab = 1
                                        isAdvertising = true
                                        connectionsClient.startAdvertising(
                                            deviceName,
                                            serviceId,
                                            connectionLifecycleCallback,
                                            AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
                                        )
                                    }
                                    .padding(16.dp)
                            ) {
                                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                                    Icon(Icons.Default.ArrowDownward, null, tint = Color.White, modifier = Modifier.size(28.dp))
                                    Column {
                                        Text("RECEIVE", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                        Text("Show QR & Radar", color = Color.White.copy(0.8f), fontSize = 11.sp)
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // কুইক QR স্ক্যান বাটন
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(GlassCard)
                                .border(1.dp, GlassBorder, RoundedCornerShape(20.dp))
                                .clickable {
                                    val options = ScanOptions()
                                    options.setPrompt("Scan Receiver's SwiftDrop QR")
                                    options.setBeepEnabled(true)
                                    qrScannerLauncher.launch(options)
                                }
                                .padding(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.QrCodeScanner, null, tint = NeonCyan)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Scan QR Code to Quick Connect", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        // সিলেক্ট করা ফাইল লিস্ট ও সেন্ড বাটন
                        if (selectedFiles.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${selectedFiles.size} files ready", color = Color.LightGray, fontSize = 13.sp)
                                Button(
                                    onClick = {
                                        val targetId = connectedEndpointId
                                        if (targetId == null) {
                                            Toast.makeText(context, "আগে রাডার বা QR দিয়ে ফোন কানেক্ট করো!", Toast.LENGTH_SHORT).show()
                                        } else {
                                            sendFilesToEndpoint(context, connectionsClient, targetId, selectedFiles.toList()) { sentName ->
                                                transferHistory.add(0, HistoryRecord(sentName, "Sent", true))
                                            }
                                            selectedFiles.clear()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Text("Send Now", color = Color.Black, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                1 -> {
                    // রিসিভ ও QR কোড স্ক্রিন
                    val qrBitmap = remember(deviceName) { generateQrBitmap(deviceName) }
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(32.dp))
                                .background(GlassCard)
                                .border(1.dp, GlassBorder, RoundedCornerShape(32.dp))
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (qrBitmap != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(Color.White)
                                            .padding(12.dp)
                                    ) {
                                        Image(
                                            bitmap = qrBitmap.asImageBitmap(),
                                            contentDescription = "QR",
                                            modifier = Modifier.size(180.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(16.dp))
                                Text("Device: $deviceName", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text("Visible to nearby devices...", color = NeonCyan, fontSize = 12.sp)
                            }
                        }
                    }
                }
                2 -> {
                    // হিস্ট্রি স্ক্রিন
                    if (transferHistory.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("No transfer history yet", color = Color.Gray)
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(transferHistory) { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(GlassCard)
                                        .border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
                                        .padding(16.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = item.name,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = if (item.isSent) "Sent" else "Saved in Downloads",
                                        color = if (item.isSent) NeonBlue else SuccessGreen,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // বটম নেভিগেশন বার (iOS Pill Style)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(GlassCard)
                .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                .padding(6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            val navItems = listOf(
                Pair("Drop", Icons.Default.WifiTethering),
                Pair("Receive", Icons.Default.QrCode),
                Pair("History", Icons.Default.History)
            )
            navItems.forEachIndexed { index, pair ->
                val active = selectedTab == index
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (active) NeonBlue.copy(0.2f) else Color.Transparent)
                        .clickable {
                            selectedTab = index
                            if (index == 1 && !isAdvertising) {
                                isAdvertising = true
                                connectionsClient.startAdvertising(
                                    deviceName, serviceId, connectionLifecycleCallback,
                                    AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
                                )
                            }
                        }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(pair.second, null, tint = if (active) NeonCyan else Color.Gray, modifier = Modifier.size(20.dp))
                    if (active) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(pair.first, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun RadarView(
    isScanning: Boolean,
    devices: List<DiscoveredDevice>,
    onToggleScan: () -> Unit,
    onDeviceClick: (DiscoveredDevice) -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "radar")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.8f,
        targetValue = 1.3f,
        animationSpec = infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(RoundedCornerShape(30.dp))
            .background(GlassCard)
            .border(1.dp, GlassBorder, RoundedCornerShape(30.dp))
            .clickable { onToggleScan() },
        contentAlignment = Alignment.Center
    ) {
        if (isScanning) {
            Box(Modifier.size(160.dp).scale(pulse).clip(CircleShape).background(NeonBlue.copy(0.12f)))
            Box(Modifier.size(110.dp).scale(pulse).clip(CircleShape).background(NeonPurple.copy(0.18f)))
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(NeonCyan, NeonBlue))),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Radar, null, tint = Color.White, modifier = Modifier.size(30.dp))
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (isScanning) "Scanning nearby..." else "Tap Radar to Search",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            if (devices.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    devices.forEach { dev ->
                        AssistChip(
                            onClick = { onDeviceClick(dev) },
                            label = { Text(dev.name, color = Color.White, fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.Smartphone, null, tint = NeonCyan, modifier = Modifier.size(16.dp)) }
                        )
                    }
                }
            }
        }
    }
}

// হেল্পার ফাংশনসমূহ
fun generateQrBitmap(content: String): Bitmap? {
    return try {
        val writer = QRCodeWriter()
        val bitMatrix = writer.encode(content, BarcodeFormat.QR_CODE, 512, 512)
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.RGB_565)
        for (x in 0 until 512) {
            for (y in 0 until 512) {
                bmp.setPixel(x, y, if (bitMatrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        }
        bmp
    } catch (e: Exception) {
        null
    }
}

fun getFileDetails(context: Context, uri: Uri): Pair<String, String> {
    var name = "file_${System.currentTimeMillis()}"
    var size = "Unknown"
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (cursor.moveToFirst()) {
            if (nameIndex != -1) name = cursor.getString(nameIndex)
            if (sizeIndex != -1) {
                val bytes = cursor.getLong(sizeIndex)
                size = "${bytes / (1024 * 1024)} MB"
            }
        }
    }
    return Pair(name, size)
}

fun sendFilesToEndpoint(
    context: Context,
    client: ConnectionsClient,
    endpointId: String,
    files: List<SelectedFile>,
    onSent: (String) -> Unit
) {
    files.forEach { fileItem ->
        try {
            // প্রথমে ফাইলের আসল নাম পাঠানো হচ্ছে
            val namePayload = Payload.fromBytes(fileItem.name.toByteArray(StandardCharsets.UTF_8))
            client.sendPayload(endpointId, namePayload)

            // এরপর আসল ফাইল পাঠানো হচ্ছে
            val pfd = context.contentResolver.openFileDescriptor(fileItem.uri, "r")
            if (pfd != null) {
                val filePayload = Payload.fromFile(pfd)
                client.sendPayload(endpointId, filePayload)
                onSent(fileItem.name)
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Error sending ${fileItem.name}", Toast.LENGTH_SHORT).show()
        }
    }
}

fun createConnectionCallback(
    context: Context,
    client: ConnectionsClient,
    onConnected: (String, String) -> Unit,
    onDisconnected: () -> Unit,
    onProgress: (Float, Boolean) -> Unit,
    onFileNameReceived: (String) -> Unit,
    onFileSaved: (String) -> Unit
): ConnectionLifecycleCallback {
    var pendingName = "Unknown Device"
    var currentFileName = "SwiftDrop_${System.currentTimeMillis()}"

    return object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            pendingName = info.endpointName
            // অটো-অ্যাক্সেপ্ট কানেকশন
            client.acceptConnection(endpointId, object : PayloadCallback() {
                override fun onPayloadReceived(epId: String, payload: Payload) {
                    if (payload.type == Payload.Type.BYTES) {
                        val bytes = payload.asBytes()
                        if (bytes != null) {
                            currentFileName = String(bytes, StandardCharsets.UTF_8)
                            onFileNameReceived(currentFileName)
                        }
                    } else if (payload.type == Payload.Type.FILE) {
                        val javaFile = payload.asFile()?.asJavaFile()
                        if (javaFile != null) {
                            try {
                                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                                val outFile = File(downloadsDir, currentFileName)
                                javaFile.inputStream().use { inputStream ->
                                    FileOutputStream(outFile).use { output ->
                                        inputStream.copyTo(output)
                                    }
                                }
                                onFileSaved(currentFileName)
                                Toast.makeText(context, "Saved: $currentFileName", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    }
                }

                override fun onPayloadTransferUpdate(epId: String, update: PayloadTransferUpdate) {
                    if (update.totalBytes > 0) {
                        val progress = update.bytesTransferred.toFloat() / update.totalBytes.toFloat()
                        val isActive = update.status == PayloadTransferUpdate.Status.IN_PROGRESS
                        onProgress(progress, isActive)
                    }
                }
            })
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                onConnected(endpointId, pendingName)
                Toast.makeText(context, "Connected to $pendingName", Toast.LENGTH_SHORT).show()
            }
        }

        override fun onDisconnected(endpointId: String) {
            onDisconnected()
            Toast.makeText(context, "Disconnected", Toast.LENGTH_SHORT).show()
        }
    }
}
