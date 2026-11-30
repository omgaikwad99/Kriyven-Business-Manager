import type { Language } from '../i18n/I18nContext';

export interface Tutorial {
  id: string;
  title: string;
  steps: string[];
}

/** Step-by-step tutorials. Fully translated so owners can learn in their own language. */
export const TUTORIALS: Record<Language, Tutorial[]> = {
  en: [
    {
      id: 'getting-started',
      title: 'Getting started',
      steps: [
        'Click "Start free" and enter your name, email, a password and your business name.',
        'Choose a template that fits, or "Other business" if none does.',
        'For "Other business", describe what you do in two or three sentences and press "Suggest a setup".',
        'Review the records, fields and stages that are proposed, then accept to create your business.',
        'Install Kriyven on your phone from the browser menu ("Add to Home screen") for one-tap access.',
      ],
    },
    {
      id: 'customize-ai',
      title: 'Customize with AI',
      steps: [
        'Open Settings → Customize with AI (owners only).',
        'Write the change in plain words, e.g. "add date field Delivery date to Order".',
        'Review the preview: every added, changed or removed item is listed, with warnings.',
        'Press "Approve and activate" to apply it, or "Reject" to discard it.',
        'Changed your mind? Restore any older version from the version list.',
      ],
    },
    {
      id: 'workflows',
      title: 'Workflows and approvals',
      steps: [
        'Open a record and look at "Move to next stage" to see the allowed next steps.',
        'Some steps need certain fields filled in first; the app tells you which ones.',
        'Steps marked "needs approval" are sent to the owner instead of being applied immediately.',
        'Owners approve or reject requests from the Approvals page; the requester is notified.',
        "Every change is recorded in the record's History.",
      ],
    },
    {
      id: 'inventory',
      title: 'Inventory and stock',
      steps: [
        'Open the inventory page and add an item with its unit (kg, bag, litre…) and a low-stock alert level.',
        'Record a Receipt when stock comes in and an Issue when it is used or sold.',
        'If the network drops while saving, simply press Save again – stock is never counted twice.',
        'Items at or below their alert level are marked "Low" and the team is notified.',
      ],
    },
  ],
  hi: [
    {
      id: 'getting-started',
      title: 'शुरुआत कैसे करें',
      steps: [
        '"मुफ़्त शुरू करें" दबाएँ और अपना नाम, ईमेल, पासवर्ड और व्यवसाय का नाम भरें।',
        'अपने काम से मिलता टेम्पलेट चुनें, या कोई न मिले तो "Other business" चुनें।',
        '"Other business" के लिए दो-तीन वाक्यों में अपना काम बताएँ और "सेटअप सुझाएँ" दबाएँ।',
        'सुझाए गए रिकॉर्ड, फ़ील्ड और चरण देखें, फिर मंज़ूर करके अपना व्यवसाय बनाएँ।',
        'ब्राउज़र मेनू से "Add to Home screen" करके Kriyven को फ़ोन पर इंस्टॉल करें।',
      ],
    },
    {
      id: 'customize-ai',
      title: 'AI से बदलाव करें',
      steps: [
        'Settings → Customize with AI खोलें (केवल मालिक)।',
        'बदलाव सरल शब्दों में लिखें, जैसे "add date field Delivery date to Order"।',
        'प्रीव्यू देखें: हर जोड़ा, बदला या हटाया गया हिस्सा चेतावनियों के साथ दिखता है।',
        'लागू करने के लिए "मंज़ूर करें और लागू करें" दबाएँ, या "अस्वीकार करें"।',
        'मन बदल गया? संस्करण सूची से कोई भी पुराना संस्करण वापस लाएँ।',
      ],
    },
    {
      id: 'workflows',
      title: 'वर्कफ़्लो और मंज़ूरी',
      steps: [
        'कोई रिकॉर्ड खोलें और "अगले चरण में ले जाएँ" में अनुमत अगले कदम देखें।',
        'कुछ कदमों से पहले कुछ फ़ील्ड भरने ज़रूरी होते हैं; ऐप बताता है कौन से।',
        '"मंज़ूरी चाहिए" वाले कदम सीधे लागू होने की बजाय मालिक के पास जाते हैं।',
        'मालिक Approvals पेज से मंज़ूर या अस्वीकार करते हैं; अनुरोध करने वाले को सूचना मिलती है।',
        'हर बदलाव रिकॉर्ड के इतिहास में दर्ज होता है।',
      ],
    },
    {
      id: 'inventory',
      title: 'इन्वेंटरी और स्टॉक',
      steps: [
        'इन्वेंटरी पेज खोलें और आइटम को उसकी यूनिट (kg, बैग, लीटर…) और कम-स्टॉक सीमा के साथ जोड़ें।',
        'माल आने पर Receipt और इस्तेमाल या बिक्री पर Issue दर्ज करें।',
        'सेव करते समय नेटवर्क चला जाए तो बस फिर से सेव दबाएँ – स्टॉक दो बार नहीं गिना जाता।',
        'सीमा तक या उससे कम स्टॉक वाले आइटम "कम" दिखते हैं और टीम को सूचना मिलती है।',
      ],
    },
  ],
  mr: [
    {
      id: 'getting-started',
      title: 'सुरुवात कशी करावी',
      steps: [
        '"मोफत सुरू करा" दाबा आणि तुमचे नाव, ईमेल, पासवर्ड आणि व्यवसायाचे नाव भरा.',
        'तुमच्या कामाशी जुळणारा टेम्पलेट निवडा, किंवा कोणताही जुळत नसेल तर "Other business" निवडा.',
        '"Other business" साठी दोन-तीन वाक्यांत तुमचे काम सांगा आणि "सेटअप सुचवा" दाबा.',
        'सुचवलेले रेकॉर्ड, फील्ड आणि टप्पे तपासा, मग मंजूर करून व्यवसाय तयार करा.',
        'ब्राउझर मेनूमधून "Add to Home screen" करून Kriyven फोनवर इंस्टॉल करा.',
      ],
    },
    {
      id: 'customize-ai',
      title: 'AI ने बदल करा',
      steps: [
        'Settings → Customize with AI उघडा (फक्त मालक).',
        'बदल सोप्या शब्दांत लिहा, उदा. "add date field Delivery date to Order".',
        'पूर्वावलोकन पहा: प्रत्येक जोडलेला, बदललेला किंवा काढलेला भाग इशाऱ्यांसह दिसतो.',
        'लागू करण्यासाठी "मंजूर करा आणि लागू करा" दाबा, किंवा "नाकारा".',
        'विचार बदलला? आवृत्ती यादीतून कोणतीही जुनी आवृत्ती परत आणा.',
      ],
    },
    {
      id: 'workflows',
      title: 'वर्कफ्लो आणि मंजुरी',
      steps: [
        'एखादा रेकॉर्ड उघडा आणि "पुढील टप्प्यावर न्या" मध्ये परवानगी असलेले पुढचे टप्पे पहा.',
        'काही टप्प्यांपूर्वी काही फील्ड भरणे आवश्यक असते; ॲप कोणते ते सांगते.',
        '"मंजुरी आवश्यक" असलेले टप्पे थेट लागू न होता मालकाकडे जातात.',
        'मालक Approvals पानावरून मंजूर किंवा नाकारतात; विनंती करणाऱ्याला सूचना मिळते.',
        'प्रत्येक बदल रेकॉर्डच्या इतिहासात नोंदवला जातो.',
      ],
    },
    {
      id: 'inventory',
      title: 'इन्व्हेंटरी आणि साठा',
      steps: [
        'इन्व्हेंटरी पान उघडा आणि वस्तू तिच्या युनिटसह (kg, पोते, लिटर…) आणि कमी-साठा मर्यादेसह जोडा.',
        'माल आल्यावर Receipt आणि वापर किंवा विक्रीवर Issue नोंदवा.',
        'जतन करताना नेटवर्क गेले तर फक्त पुन्हा जतन करा दाबा – साठा दोनदा मोजला जात नाही.',
        'मर्यादेपर्यंत किंवा त्याखालील वस्तू "कमी" म्हणून दिसतात आणि टीमला सूचना मिळते.',
      ],
    },
  ],
};
