import java.util.Properties

plugins {
    id("com.android.application")
    id("com.google.gms.google-services")
}

// Signature de la version finale : clé personnelle rangée dans appli-android/signature/
// (à sauvegarder précieusement : sans elle, impossible de mettre l'appli à jour).
val proprietes = Properties()
val fichierSignature: File = rootProject.file("signature/signature.properties")
if (fichierSignature.exists()) fichierSignature.inputStream().use { proprietes.load(it) }

android {
    namespace = "fr.cabinet.porte"
    compileSdk = 37

    defaultConfig {
        applicationId = "fr.cabinet.porte"
        minSdk = 29          // Android 10
        targetSdk = 37       // Android 17
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (fichierSignature.exists()) create("finale") {
            storeFile = rootProject.file("signature/" + proprietes.getProperty("fichier"))
            storePassword = proprietes.getProperty("motDePasse")
            keyAlias = proprietes.getProperty("alias")
            keyPassword = proprietes.getProperty("motDePasse")
        }
    }

    buildFeatures { buildConfig = true; resValues = true }

    buildTypes {
        // Version du praticien : prête à l'emploi, SANS mode essai ni fausses arrivées.
        release {
            // Version finale : verrouillée (non débogable), allégée et optimisée.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (fichierSignature.exists()) signingConfig = signingConfigs.getByName("finale")
            buildConfigField("boolean", "ESSAI", "false")
            resValue("string", "nom_appli", "Portier de poche")
            resValue("string", "nom_icone_ouvrir", "Ouvrir la porte")
        }
        // Version de test (pour les essais) : identique, mais avec le mode essai et les fausses arrivées.
        // Appli séparée (« Portier de poche (test) ») qui s'installe À CÔTÉ de la vraie.
        create("essai") {
            initWith(getByName("release"))
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "ESSAI", "true")
            resValue("string", "nom_appli", "Portier de poche (test)")
            resValue("string", "nom_icone_ouvrir", "Ouvrir (test)")
        }
        debug {
            buildConfigField("boolean", "ESSAI", "true")
            resValue("string", "nom_appli", "Portier de poche (debug)")
            resValue("string", "nom_icone_ouvrir", "Ouvrir (debug)")
        }
    }
}
// Bibliothèques : uniquement Google et JetBrains.
//  - Firebase Messaging (Google) : réception instantanée des alertes, même appli fermée ;
//  - JUnit sert seulement aux tests automatiques sur l'ordinateur (pas dans l'appli).
dependencies {
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-messaging")
    testImplementation("junit:junit:4.13.2")
}
