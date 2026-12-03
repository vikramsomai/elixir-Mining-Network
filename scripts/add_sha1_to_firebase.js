const fs = require('fs');
const { GoogleAuth } = require('google-auth-library');

async function addShaCertificate() {
    try {
        const auth = new GoogleAuth({
            keyFile: './scripts/firebase-service.json',
            scopes: ['https://www.googleapis.com/auth/cloud-platform', 'https://www.googleapis.com/auth/firebase']
        });

        const client = await auth.getClient();
        const projectId = 'elixir-mining-app';
        const appId = '1:187179770639:android:3f8da27ab9ceae5a0f547a';

        // 1. First, list existing SHA certificates
        const listUrl = `https://firebase.googleapis.com/v1beta1/projects/${projectId}/androidApps/${appId}/sha`;
        console.log(`Checking existing SHA certificates for app: ${appId}...`);
        
        try {
            const listRes = await client.request({ url: listUrl });
            console.log('Existing certificates:', JSON.stringify(listRes.data, null, 2));
        } catch (e) {
            console.log('Error listing SHA certificates:', e.message);
        }

        // 2. Add local debug keystore SHA-1
        // EF:9A:D0:3E:87:18:07:75:82:DE:8D:7A:CC:E2:93:1F:A7:A3:39:48
        const targetSha1 = 'EF:9A:D0:3E:87:18:07:75:82:DE:8D:7A:CC:E2:93:1F:A7:A3:39:48';
        console.log(`Adding SHA-1: ${targetSha1}...`);
        
        const addUrl = `https://firebase.googleapis.com/v1beta1/projects/${projectId}/androidApps/${appId}/sha`;
        const addRes = await client.request({
            url: addUrl,
            method: 'POST',
            data: {
                shaHash: targetSha1,
                certType: 'SHA_1'
            }
        });
        console.log('Successfully added SHA-1:', JSON.stringify(addRes.data, null, 2));

        // 3. Add local debug keystore SHA-256 as well
        const targetSha256 = 'D9:83:F2:F1:85:F9:18:DE:CB:75:69:DC:C9:4F:A9:11:14:48:35:78:C4:E4:A6:6A:5F:1D:16:03:F2:2B:1A:98';
        console.log(`Adding SHA-256: ${targetSha256}...`);
        const addRes2 = await client.request({
            url: addUrl,
            method: 'POST',
            data: {
                shaHash: targetSha256,
                certType: 'SHA_256'
            }
        });
        console.log('Successfully added SHA-256:', JSON.stringify(addRes2.data, null, 2));

        // 4. Download updated google-services.json configuration
        console.log('Fetching updated google-services.json config...');
        const configUrl = `https://firebase.googleapis.com/v1beta1/projects/${projectId}/androidApps/${appId}/config`;
        const configRes = await client.request({ url: configUrl });
        if (configRes.data && configRes.data.configFileContents) {
            const decoded = Buffer.from(configRes.data.configFileContents, 'base64').toString('utf-8');
            fs.writeFileSync('./app/google-services.json', decoded, 'utf-8');
            console.log('Successfully updated ./app/google-services.json!');
        }

    } catch (error) {
        console.error('Fatal error adding SHA certificate:', error.response ? error.response.data : error.message);
    }
}

addShaCertificate();
