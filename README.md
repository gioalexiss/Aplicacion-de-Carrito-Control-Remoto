<div align="right">

#  RC Car UPIIZ

### App Android para controlar un carro a control remoto con cámara en vivo

**Instituto Politécnico Nacional**<br>
**Unidad Profesional Interdisciplinaria de Ingeniería Campus Zacatecas (UPIIZ)**

---

**Equipo**

Giovanni Alexis Rodríguez González<br>
Luis Eduardo Jaime Carrillo<br>
Esaú Flores Reyes

</div>

##  Descripción

RC Car UPIIZ es una aplicación Android que controla un carro a control remoto construido con una ESP32-CAM. El celular envía los comandos de movimiento por Bluetooth Low Energy y recibe el video de la cámara por Wi-Fi, así que se puede manejar el carro viendo lo que tiene enfrente.

##  Funciones

- **Conexión Bluetooth LE**: busca el carro por su nombre (`RC Car UPIIZ`), sin vincularlo antes, y se reconecta solo si se pierde la señal.
- **Cruceta de dirección**: adelante, atrás, izquierda, derecha y ALTO. El carro avanza mientras se mantiene presionado el botón y se detiene al soltarlo.
- **Tres velocidades**: Lento, Normal y Turbo.
- **Video en vivo** desde la cámara de la ESP32-CAM.
- **Fotos** que se guardan en la galería (`Pictures/RC_Car`).
- **Grabación de video** en MP4 (`Movies/RC_Car`).
- **Sensor de distancia**: muestra los centímetros al obstáculo y avisa si está a menos de 25 cm.
- **Seguridad**: el carro se detiene si la app pasa a segundo plano o se pierde la conexión.

