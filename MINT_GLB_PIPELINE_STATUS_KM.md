# Hh Mint GLB Auto Download — កំណែជួសជុល

- GitHub Actions ទាញ Catalog និង GLB មុនពេល Gradle build។
- ការទាញយកនីមួយៗមាន retry 5 ដង និង timeout 90 វិនាទី។
- Script ពិនិត្យ GLB header `glTF`, ទំហំឯកសារ និង manifest មុន Build។
- APK verification អានឈ្មោះឯកសារពិតពី `manifest.json` មិនសន្មត់ឈ្មោះ `person_01.glb` ឬ `vehicle_01.glb` ទេ។
- Verify ពិនិត្យទាំងក្រុម people និង vehicles និង signature របស់ GLB ក្នុង APK។

ចំណាំ:
- មិនអាចធានា 100% ថា Mint server ឬ network ដំណើរការគ្រប់ពេលបានទេ។ បើ Catalog/GLB URL មិនអាចប្រើបាន Workflow នឹងបង្ហាញ error និងឈប់ មិនបង្កើត APK ដែលខ្វះ assets ទេ។
- GLB ត្រូវបានបញ្ចូលក្នុង APK ជា assets ប៉ុណ្ណោះ។ Renderer បច្ចុប្បន្នមិនទាន់បង្ហាញ GLB ដោយផ្ទាល់ទេ ប្រសិនបើមិនមាន GLB importer/converter។
- ត្រូវពិនិត្យអាជ្ញាបណ្ណម៉ូដែលនីមួយៗ មុនប្រើ ឬចែកចាយ។
