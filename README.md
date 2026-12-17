# Cryptolens Licensing for Java

This repository contains examples of how to verify license keys in Java applications.

This library is continuously being improved. Please contact us at support@cryptolens.io should you have any questions.

See the [Javadoc](https://help.cryptolens.io/api/java/) and the [example application](example-app) for more details.

## Adding the library

This library can be installed using Maven Central, for more information, please refer to [this page](https://central.sonatype.com/artifact/io.cryptolens/cryptolens/). If you do not want to use Maven, you can use the jar file attached to the latest [release](https://github.com/Cryptolens/cryptolens-java/releases). If you use the jar file, you need to install gson manually.

If you plan to run the library on other platforms, it is possible to use the library without `oshi-core`. If you choose to skip the `oshi-core` dependency, `GetMachineCode` and `IsOnRightMachine` need to be called with the version parameter set to 3. For example, `Helpers.GetMachineCode(3)` or `Helpers.IsOnRightMachine(license, 3)`. If your application will run on an Android device, we recommend to use a different way to obtain the machine code, which is described [here](https://help.cryptolens.io/getting-started/ios-android).

## Example

### Key verification

You can use the same code for RSA and ML-DSA-44. `Key.Activate` selects the signature algorithm from your public key and verifies the response.

* **RSA** — Copy the XML public key from the [Quick Start guide](https://app.cryptolens.io/docs/api/v3/QuickStart#api-keys).
* **ML-DSA-44** — Copy the one-line **ML-DSA Publisher Public Key** from [Account Security](https://app.cryptolens.io/Security#license-signing-keys) under **License Signing Keys**. The SDK also accepts PEM. Use JDK 24 or later, or a JCA provider that supports ML-DSA-44.

```java
import io.cryptolens.methods.*;
import io.cryptolens.models.*;

public class Main {
    public static void main(String[] args) {
        String publicKey = "YOUR_PUBLIC_KEY";
        String token = "YOUR_ACCESS_TOKEN";
        int productId = 1234;
        String key = "YOUR_LICENSE_KEY";
        String machineCode = Helpers.GetMachineCode(3);
        if (machineCode == null || machineCode.isEmpty()) {
            System.out.println("Could not identify this machine.");
            return;
        }

        LicenseKey license = Key.Activate(
            token, publicKey, new ActivateModel(productId, key, machineCode));

        if (license == null || license.Block || license.HasExpired()
                || !Helpers.IsOnRightMachine(license, machineCode)) {
            System.out.println("The license is not valid for this machine.");
            return;
        }

        System.out.println("The license is valid!");
    }
}
```

To use this example with your product, replace the first four values.

* `publicKey` — Your RSA or ML-DSA-44 public key.
* `token` — An access token with the **Activate** permission. You can find it under **API Keys** in the [Quick Start guide](https://app.cryptolens.io/docs/api/v3/QuickStart#api-keys).
* `productId` — The ID of your product, shown on the product page.
* `key` — The license key you want to verify. For testing, use a key from the product page.
* `machineCode` — A unique identifier that the SDK generates for the device.

For new Windows, macOS and Linux integrations, use `Helpers.GetMachineCode(3)`. Version 2 is Windows-only. For existing installations, keep the version used for activation when it is supported on that platform. Changing it can make an existing device appear to be a new one.

> **Note** — This example assumes that [node-locking](https://help.cryptolens.io/licensing-models/node-locked) is enabled. If **Maximum Number of Machines** is set to `0`, `Key.Activate` does not register the device. For an unregistered device, `Helpers.IsOnRightMachine` returns `false` even if the license is valid. If you don't use node-locking, remove `|| !Helpers.IsOnRightMachine(license, machineCode)` from the `if` statement.

See the [key verification tutorial](https://help.cryptolens.io/examples/key-verification) for more details.

To retrieve a license without activating a machine, use an access token with the GetKey permission.

```java
LicenseKey license = Key.GetKey(token, publicKey, new GetKeyModel(productId, key));
```

### Offline activation (saving/loading licenses)

After a successful activation, you can save the signed response and load it later using the same public key. You can also use `LoadFromString` with the contents of a downloaded `.skm` activation file.

```java
String licenseString = license.SaveAsString();
LicenseKey saved = LicenseKey.LoadFromString(publicKey, licenseString);
```

To accept licenses signed within the last 30 days, pass `30` as the third argument.

```java
LicenseKey saved = LicenseKey.LoadFromString(publicKey, licenseString, 30);
```

`LoadFromString` verifies the signature and returns `null` if verification fails. Before using a saved license, check that `saved.ProductId` matches your product and that `key.equalsIgnoreCase(saved.Key)` is true. If your RSA token hides the key, you can only match the product. Apply the same license checks as in the activation example.

### Floating licenses

For [floating licenses](https://help.cryptolens.io/licensing-models/floating), pass the floating time interval in seconds and the maximum overdraft to `ActivateModel`. This example uses a five-minute interval and allows one extra machine.

```java
LicenseKey license = Key.Activate(
    token, publicKey, new ActivateModel(productId, key, machineCode, 300, 1));
if (license == null || license.Block || license.HasExpired()
        || !Helpers.IsOnRightMachine(license, machineCode, true, true)) {
    System.out.println("The license is not valid for this machine.");
}
```

Renew the floating license by calling `Key.Activate` again before the interval expires. When checking a saved license, `Helpers.IsOnRightMachine` requires a matching lease with a future `FloatingExpires` timestamp.

When an access token hides the machine limit on an ML-DSA license, `MaxNoOfMachines` is `-1` (unknown). An explicit `0` means unlimited.

### Deactivation

To deactivate a machine, use an access token with the Deactivate permission.

```java
boolean deactivated = Key.Deactivate(token, new DeactivateModel(productId, key, machineCode));
```

A floating license is released automatically when the interval expires. To release it earlier, pass `true` as the last argument.

```java
boolean deactivated = Key.Deactivate(token, new DeactivateModel(productId, key, machineCode, true));
```

### Calling through the license server

If your customer uses the [License Server](https://github.com/Cryptolens/license-server), set `LicenseServerUrl` on the request before calling `Key.Activate` or `Key.GetKey`.

```java
GetKeyModel model = new GetKeyModel(productId, key);
model.LicenseServerUrl = "http://10.1.1.6:8080";
LicenseKey license = Key.GetKey(token, publicKey, model);
```

For ML-DSA-44, use the **ML-DSA Response Public Key** from the License Server page when the server signs responses locally. If it forwards responses signed by Devolens, use the **ML-DSA Publisher Public Key** from Account Security.
