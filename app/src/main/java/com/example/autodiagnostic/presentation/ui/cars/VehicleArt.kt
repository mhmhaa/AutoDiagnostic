package com.example.autodiagnostic.presentation.ui.cars

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.autodiagnostic.R
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.VehicleBody
import com.example.autodiagnostic.data.VehiclePaint

private val Outline = Color(0xFF142B4D)

private data class PaintArt(
    @DrawableRes val blue: Int,
    @DrawableRes val silver: Int,
    @DrawableRes val graphite: Int,
    @DrawableRes val white: Int,
    @DrawableRes val red: Int,
    @DrawableRes val green: Int
) {
    @DrawableRes
    operator fun get(paint: VehiclePaint): Int = when (paint) {
        VehiclePaint.BLUE -> blue
        VehiclePaint.SILVER -> silver
        VehiclePaint.GRAPHITE -> graphite
        VehiclePaint.WHITE -> white
        VehiclePaint.RED -> red
        VehiclePaint.GREEN -> green
    }
}

@DrawableRes
private fun vehicleImage(body: VehicleBody, paint: VehiclePaint): Int = carDrawables.getValue(body)[paint]

@Composable
internal fun VehicleIllustration(appearance: VehicleAppearance, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(vehicleImage(appearance.body ?: VehicleBody.SEDAN, appearance.paint)),
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Fit
    )
}

private val carDrawables = mapOf(
    VehicleBody.SEDAN to PaintArt(
        blue = R.drawable.vehicle_sedan_blue,
        silver = R.drawable.vehicle_sedan_silver,
        graphite = R.drawable.vehicle_sedan_graphite,
        white = R.drawable.vehicle_sedan_white,
        red = R.drawable.vehicle_sedan_red,
        green = R.drawable.vehicle_sedan_green
    ),
    VehicleBody.HATCHBACK to PaintArt(
        blue = R.drawable.vehicle_hatchback_blue,
        silver = R.drawable.vehicle_hatchback_silver,
        graphite = R.drawable.vehicle_hatchback_graphite,
        white = R.drawable.vehicle_hatchback_white,
        red = R.drawable.vehicle_hatchback_red,
        green = R.drawable.vehicle_hatchback_green
    ),
    VehicleBody.WAGON to PaintArt(
        blue = R.drawable.vehicle_wagon_blue,
        silver = R.drawable.vehicle_wagon_silver,
        graphite = R.drawable.vehicle_wagon_graphite,
        white = R.drawable.vehicle_wagon_white,
        red = R.drawable.vehicle_wagon_red,
        green = R.drawable.vehicle_wagon_green
    ),
    VehicleBody.SUV to PaintArt(
        blue = R.drawable.vehicle_suv_blue,
        silver = R.drawable.vehicle_suv_silver,
        graphite = R.drawable.vehicle_suv_graphite,
        white = R.drawable.vehicle_suv_white,
        red = R.drawable.vehicle_suv_red,
        green = R.drawable.vehicle_suv_green
    ),
    VehicleBody.PICKUP to PaintArt(
        blue = R.drawable.vehicle_pickup_blue,
        silver = R.drawable.vehicle_pickup_silver,
        graphite = R.drawable.vehicle_pickup_graphite,
        white = R.drawable.vehicle_pickup_white,
        red = R.drawable.vehicle_pickup_red,
        green = R.drawable.vehicle_pickup_green
    ),
    VehicleBody.COUPE to PaintArt(
        blue = R.drawable.vehicle_coupe_blue,
        silver = R.drawable.vehicle_coupe_silver,
        graphite = R.drawable.vehicle_coupe_graphite,
        white = R.drawable.vehicle_coupe_white,
        red = R.drawable.vehicle_coupe_red,
        green = R.drawable.vehicle_coupe_green
    ),
    VehicleBody.MINIVAN to PaintArt(
        blue = R.drawable.vehicle_minivan_blue,
        silver = R.drawable.vehicle_minivan_silver,
        graphite = R.drawable.vehicle_minivan_graphite,
        white = R.drawable.vehicle_minivan_white,
        red = R.drawable.vehicle_minivan_red,
        green = R.drawable.vehicle_minivan_green
    )
)

@Composable
internal fun AddVehicleEmblem(modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(78.dp)) {
            val w = size.width
            val h = size.height
            val triangle = Path().apply {
                moveTo(w * 0.20f, h * 0.10f)
                quadraticTo(w * 0.09f, h * 0.08f, w * 0.13f, h * 0.22f)
                lineTo(w * 0.32f, h * 0.85f)
                quadraticTo(w * 0.36f, h * 0.98f, w * 0.46f, h * 0.89f)
                lineTo(w * 0.88f, h * 0.47f)
                quadraticTo(w * 1.00f, h * 0.35f, w * 0.85f, h * 0.31f)
                close()
            }
            drawPath(triangle, Brush.linearGradient(listOf(Color(0xFFDAEAFF), Color(0xFFBED9FA))))
            drawPath(triangle, Color(0xFF93B8E5), style = Stroke(1.dp.toPx()))
            val x = w * 0.45f
            val y = h * 0.46f
            val arm = 11.dp.toPx()
            drawLine(Outline, Offset(x - arm, y), Offset(x + arm, y), 3.dp.toPx(), StrokeCap.Round)
            drawLine(Outline, Offset(x, y - arm), Offset(x, y + arm), 3.dp.toPx(), StrokeCap.Round)
        }
    }
}
